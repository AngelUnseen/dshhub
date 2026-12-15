package com.scb.dshhub.infra.plugin.npm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;

import com.scb.dshhub.domain.shared.exception.DomainBadGatewayException;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;

import com.scb.dshhub.domain.shared.exception.DomainConflictException;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scb.dshhub.domain.plugin.source.NpmPackageMetadata;
import com.scb.dshhub.domain.plugin.source.TarballRef;
import com.scb.dshhub.infra.http.HttpClient;
import com.scb.dshhub.infra.http.HttpClientException;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * npm registry 出站客户端（design §4.1 / §4.2 / §9.1）。
 *
 * <p>三条硬约束：
 * <ol>
 *   <li>{@link #resolveLatest(String)} 是<b>提交时刻唯一</b>的版本解析入口，成功后版本立即冻结进
 *       {@code source_payload}，后续链路只调 {@link #downloadTarball(String, String, Path)}；</li>
 *   <li>{@link #downloadTarball} 只接受<b>精确版本</b>（不接受 range / dist-tag），并校验
 *       {@code dist.integrity}——否则"扫的字节"与"上游以为的字节"可能不是同一份；</li>
 *   <li>{@link #publish} 走 npm 客户端同一条写协议（{@code PUT /{name}} + 内联
 *       {@code _attachments}），因此 Nexus / Artifactory / 自研私服<b>共用一份实现</b>：
 *       差别只在地址前缀、鉴权方式与"重复发布"的状态码，三点都在下面按注册表能力收敛，而不是各写一套。</li>
 * </ol>
 *
 * <p>读写分离：{@code registry-url} 是公开读入口（Nexus {@code npm-group}：托管 + 代理公共 npm
 * 的聚合），元数据 GET、tarball 下载以及发布文档里回写的 {@code dist.tarball} 都基于它；
 * {@code publish-url} 是写入口（Nexus {@code npm-hosted}），{@link #publish} 与令牌登录只打这里。
 * {@code publish-url} 留空时回退到 {@code registry-url}，兼容单仓库私服（如未拆分的 Verdaccio）。
 *
 * <p>写鉴权（§3.3）：优先用配置的静态令牌（{@code Bearer}），否则先试 {@code Basic}
 * 账号密码——Nexus / Artifactory / Verdaccio 都接受它；若私服只认令牌（{@code 401}），
 * 再走 {@code npm login} 等价的一次交换（{@code PUT /-/user/org.couchdb.user:<user>}）拿令牌重试一次，
 * 令牌按 TTL 缓存。账号密码只落在请求头里，不进日志、错误信息、索引或提交快照。
 *
 * <p>读取侧（元数据 GET 与 tarball 下载）仍然强制匿名只读，绝不携带任何 Authorization 头
 * （PRD v2.22 §6.2 / design §11.4）。
 *
 * <p>registry 地址为空时所有调用 fail closed：不猜默认值、不静默降级到公网 npm。
 * 作为 Bean 时绑定 {@code pluginNpmHttpClient}；探测链路另有 {@code probeRegistryPort}
 * 实例绑定专用短超时客户端，两者不可混用。
 */
@Component
public class NpmRegistryHttpClient {

    private static final Logger log = LoggerFactory.getLogger(NpmRegistryHttpClient.class);

    private static final String PACKAGE_NOT_FOUND = "PLUGIN_NPM_PACKAGE_NOT_FOUND";
    private static final String UNAUTHORIZED = "PLUGIN_NPM_UNAUTHORIZED";
    private static final String UNREACHABLE = "PLUGIN_NPM_REGISTRY_UNREACHABLE";
    private static final String PRERELEASE_ONLY = "PLUGIN_NPM_PRERELEASE_ONLY";
    private static final String PUBLISH_FAILED = "PLUGIN_NPM_REGISTRY_PUBLISH_FAILED";
    private static final String CONFLICT = "PLUGIN_CONFLICT_VERSION_EXISTS";

    /** {@code npm login} 的 legacy 端点；Nexus / Artifactory / Verdaccio 均实现。 */
    private static final String LOGIN_PATH = "/-/user/org.couchdb.user:";
    /** 代发是「一次 PUT 内联整包」，读超时不能沿用元数据 GET 的 15s。 */
    private static final Duration PUBLISH_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration LOGIN_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    /** 令牌缓存有效期刻意短于私服自身 TTL：过期重登一次，代价远小于拿失效令牌连续发包。 */
    private static final long TOKEN_TTL_MILLIS = Duration.ofMinutes(30).toMillis();
    private static final int MAX_PACKAGE_JSON_BYTES = 4 * 1024 * 1024;

    private final HttpClient httpClient;
    /** 公开读入口（Nexus npm-group）：元数据 GET、tarball 下载与安装提示的基址。 */
    private final String registryUrl;
    /** 写入口（Nexus npm-hosted）：代发 PUT 与令牌登录的基址；留空时回退 registryUrl。 */
    private final String publishUrl;
    private final String registryUsername;
    private final String registryPassword;
    private final String registryToken;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicReference<CachedToken> tokenCache = new AtomicReference<>();

    public NpmRegistryHttpClient(
            HttpClient httpClient,
            String registryUrl,
            String registryUsername,
            String registryPassword) {
        this(httpClient, registryUrl, "", registryUsername, registryPassword, "");
    }

    public NpmRegistryHttpClient(
            HttpClient httpClient,
            String registryUrl,
            String publishUrl,
            String registryUsername,
            String registryPassword) {
        this(httpClient, registryUrl, publishUrl, registryUsername, registryPassword, "");
    }

    @Autowired
    public NpmRegistryHttpClient(
            @Qualifier("pluginNpmHttpClient") HttpClient httpClient,
            @Value("${dshhub.plugin.npm.registry-url:}") String registryUrl,
            @Value("${dshhub.plugin.npm.publish-url:}") String publishUrl,
            @Value("${dshhub.plugin.npm.registry-username:}") String registryUsername,
            @Value("${dshhub.plugin.npm.registry-password:}") String registryPassword,
            @Value("${dshhub.plugin.npm.registry-token:}") String registryToken) {
        this.httpClient = httpClient;
        this.registryUrl = normalizeBaseUrl(registryUrl);
        String normalizedPublish = normalizeBaseUrl(publishUrl);
        this.publishUrl = normalizedPublish.isBlank() ? this.registryUrl : normalizedPublish;
        // 只做 null 归一化，不去 trim 用户名/密码：密码中的空格可能是有意设置的。
        this.registryUsername = registryUsername == null ? "" : registryUsername;
        this.registryPassword = registryPassword == null ? "" : registryPassword;
        this.registryToken = registryToken == null ? "" : registryToken.trim();
    }

    private static String normalizeBaseUrl(String url) {
        String trimmed = url == null ? "" : url.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    /**
     * 校验 registry 地址已配置，未配置时直接抛 {@code PLUGIN_NPM_REGISTRY_UNREACHABLE}（fail closed）。
     *
     * <p>registry 地址为空时既不猜默认值、也不静默降级到公网 npm，统一按 503 不可用处理；
     * 这是本客户端所有对外方法的共同前置校验，调用方需要提前拦截时也直接调它。
     */
    public void requireConfigured() {
        if (registryUrl.isBlank()) {
            throw new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE,
                    Map.of("registryHost", "", "retryable", false));
        }
    }

    /**
     * 按精确版本或 dist-tag 解析包元数据。
     *
     * <p>读取走匿名 GET（不携带任何 Authorization 头）；版本不存在、包不存在均按
     * {@code PLUGIN_NPM_PACKAGE_NOT_FOUND} 失败。
     *
     * @param packageName npm 包名（可带 {@code @scope/} 前缀）
     * @param versionOrDistTag 精确版本号或 dist-tag，不能为空
     * @return 解析后的元数据，包含 dist-tags、engines、依赖与完整性值
     */
    public NpmPackageMetadata resolveMetadata(String packageName, String versionOrDistTag) {
        requireConfigured();
        if (versionOrDistTag == null || versionOrDistTag.isBlank()) {
            throw new IllegalArgumentException("versionOrDistTag must not be blank");
        }
        JsonNode document = fetchDocument(packageName);
        String resolved = resolveVersion(document, versionOrDistTag, packageName);
        return toMetadata(packageName, resolved, document);
    }

    /**
     * {@code dist-tags.latest} 指向的版本；若它是预发布版本则退化为"版本表里最高的非预发布版本"，
     * 两者都没有即 {@code PLUGIN_NPM_PRERELEASE_ONLY}（design §7.4.1 D 族）。
     */
    private NpmPackageMetadata resolveLatest(String packageName) {
        requireConfigured();
        JsonNode document = fetchDocument(packageName);
        JsonNode distTags = document.path("dist-tags");
        String latest = distTags.path("latest").isTextual() ? distTags.path("latest").asText() : null;
        if (latest != null && !isPrerelease(latest)) {
            return toMetadata(packageName, latest, document);
        }
        String highestStable = highestStableVersion(document.path("versions"));
        if (highestStable == null) {
            throw new DomainUnavailableException("plugin.error.npmPrereleaseOnly", PRERELEASE_ONLY, Map.of(
                    "packageName", packageName,
                    "latestPrerelease", latest == null ? "" : latest));
        }
        return toMetadata(packageName, highestStable, document);
    }

    /**
     * 下载指定精确版本的 tarball 到本地并校验完整性。
     *
     * <p>只接受精确版本（range / dist-tag 直接拒绝）；下载强制匿名，不带任何 Authorization 头。
     * 落盘后按 {@code dist.integrity}（优先 sha512）或 {@code dist.shasum}（sha1）校验，
     * 不一致时按供应链异常失败，不重试也不静默通过。
     *
     * @param packageName npm 包名
     * @param version 已冻结的精确版本号
     * @param target tarball 落盘路径，父目录不存在会自动创建
     * @return 落盘文件的引用（路径、字节数、sha512 摘要）
     */
    private TarballRef downloadTarball(String packageName, String version, Path target) {
        requireConfigured();
        if (version == null || version.isBlank() || isRangeOrTag(version)) {
            throw new IllegalArgumentException("tarball download requires an exact frozen version");
        }
        JsonNode document = fetchDocument(packageName);
        JsonNode versions = document.path("versions");
        JsonNode versionNode = versions.path(version);
        if (!versionNode.isObject()) {
            throw new DomainBadRequestException("plugin.error.npmPackageNotFound", PACKAGE_NOT_FOUND,
                    Map.of("packageName", packageName, "version", version));
        }
        String tarballUrl = versionNode.path("dist").path("tarball").asText(null);
        if (tarballUrl == null || tarballUrl.isBlank()) {
            throw new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE,
                    Map.of("registryHost", hostOfRegistry(), "retryable", true));
        }
        String expectedIntegrity = versionNode.path("dist").path("integrity").asText("");
        String expectedShasum = versionNode.path("dist").path("shasum").asText("");
        downloadVerified(tarballUrl, target);
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(target);
        } catch (IOException e) {
            throw new IllegalStateException("failed to read the downloaded tarball", e);
        }
        String sha512 = NpmTarballNormalizer.sha512Hex(bytes);
        verifyIntegrity(expectedIntegrity, expectedShasum, bytes, sha512);
        return new TarballRef(target, bytes.length, sha512);
    }

    /**
     * 代发私服：把暂存的 tarball 以 npm 客户端同一条写协议推到 registry。
     *
     * <p>发布文档由<b>包内的 {@code package/package.json}</b> 展开而成——不是用提交页的表单值重建：
     * 私服上架的版本文档就是 {@code npm install} 之后消费的那份元数据，缺字段等于把包发成残废。
     * {@code dist} 三个值（{@code shasum} / {@code integrity} / {@code tarball}）按**本次真正上传的字节**
     * 计算，与审批记录绑定的摘要同源。
     *
     * <p>重复发布（{@code 409}，或 Artifactory 那类用 {@code 403 cannot overwrite} 表达同一件事的私服）
     * 统一抛 {@code PLUGIN_CONFLICT_VERSION_EXISTS}，由 {@code PluginPublicationWorker} 按
     * "先 view 再决定" 收敛为已上架（design §4.4）——这里绝不静默吞掉冲突。
     */
    public void publish(Path tarball, String packageName, String version) {
        requireConfigured();
        if (packageName == null || packageName.isBlank() || version == null || version.isBlank()) {
            throw publishFailed("package coordinate is incomplete", 0);
        }
        if (tarball == null || !Files.isRegularFile(tarball)) {
            throw publishFailed("staged tarball is missing", 0);
        }
        byte[] bytes;
        JsonNode packageJson;
        try {
            bytes = Files.readAllBytes(tarball);
            packageJson = readPackageJson(bytes);
        } catch (IOException e) {
            throw publishFailed("staged tarball is unreadable", 0);
        }
        String body = writeJson(publishDocument(packageJson, packageName, version, bytes));
        String uri = publishUrl + "/" + encodePackageName(packageName);

        HttpResponse response = send(uri, body, authHeaderValue(), PUBLISH_TIMEOUT);
        if (response.status() == 401) {
            // 只认 Basic 的私服第一次就成功；只认令牌的私服在这里用账号密码换令牌重试一次。
            String token = loginAndCache();
            if (!token.isBlank()) {
                response = send(uri, body, "Bearer " + token, PUBLISH_TIMEOUT);
            }
        }
        handlePublishResponse(response, packageName, version);
    }

    /**
     * 读包内根 {@code package.json}（tarball 顶层目录固定为 {@code package/}）。
     * 只读这一条条目：代发元数据必须以包内清单为准，不接受任何外部传入的版本描述。
     */
    private JsonNode readPackageJson(byte[] tarballBytes) {
        try (InputStream raw = new ByteArrayInputStream(tarballBytes);
             GzipCompressorInputStream gzip = new GzipCompressorInputStream(raw);
             TarArchiveInputStream tar = new TarArchiveInputStream(gzip)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith("package/")) {
                    continue;
                }
                String relative = name.substring("package/".length());
                if (!"package.json".equals(relative)) {
                    continue;
                }
                if (entry.getSize() > MAX_PACKAGE_JSON_BYTES) {
                    throw publishFailed("package.json in the tarball is too large", 0);
                }
                byte[] content = tar.readNBytes((int) Math.max(entry.getSize(), 0));
                return objectMapper.readTree(new String(content, StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            throw publishFailed("package.json in the tarball is unreadable", 0);
        }
        throw publishFailed("package.json is missing from the tarball", 0);
    }

    /**
     * npm 发布文档（registry 只认这一种形状）：
     * {@code _id} + {@code dist-tags} + {@code versions[v]} + 内联 {@code _attachments}。
     */
    private ObjectNode publishDocument(JsonNode packageJson, String packageName, String version, byte[] tarballBytes) {
        String fileName = tarballFileName(packageName, version);
        ObjectNode versionNode = packageJson != null && packageJson.isObject()
                ? ((ObjectNode) packageJson).deepCopy()
                : objectMapper.createObjectNode();
        versionNode.put("name", packageName);
        versionNode.put("version", version);
        versionNode.put("_id", packageName + "@" + version);
        ObjectNode dist = versionNode.putObject("dist");
        dist.put("shasum", sha1Hex(tarballBytes));
        dist.put("integrity", "sha512-" + sha512Base64(tarballBytes));
        // 发布文档里的 dist.tarball 固定指向公开读入口（group）：消费端始终经 group 拉包，
        // 即使本次 PUT 落在 hosted 仓库，也不必把 hosted 地址暴露给安装方。
        dist.put("tarball", registryUrl + "/" + encodePackageName(packageName) + "/-/" + fileName);

        ObjectNode document = objectMapper.createObjectNode();
        document.put("_id", packageName);
        document.put("name", packageName);
        document.put("description", packageJson == null ? "" : packageJson.path("description").asText(""));
        document.putObject("dist-tags").put("latest", version);
        document.putObject("versions").set(version, versionNode);
        ObjectNode attachment = document.putObject("_attachments").putObject(fileName);
        attachment.put("content_type", "application/octet-stream");
        attachment.put("data", Base64.getEncoder().encodeToString(tarballBytes));
        attachment.put("length", tarballBytes.length);
        return document;
    }

    /** npm 的 tarball 文件名去作用域前缀：{@code @scope/pkg} → {@code pkg-1.0.0.tgz}。 */
    private static String tarballFileName(String packageName, String version) {
        String unscoped = packageName.startsWith("@") && packageName.indexOf('/') > 0
                ? packageName.substring(packageName.indexOf('/') + 1)
                : packageName;
        return unscoped + "-" + version + ".tgz";
    }

    private String authHeaderValue() {
        if (!registryToken.isBlank()) {
            return "Bearer " + registryToken;
        }
        CachedToken cached = tokenCache.get();
        if (cached != null && cached.expiresAtMillis() > System.currentTimeMillis()) {
            return "Bearer " + cached.value();
        }
        return authorizationHeaderValue();
    }

    /**
     * {@code npm login} 等价交换：账号密码换一次性令牌。失败不抛错——调用方据此把
     * 原始 401 报成 {@code PLUGIN_NPM_UNAUTHORIZED}，而不是"登录失败"这一层多余语义。
     */
    private String loginAndCache() {
        if (registryUsername.isBlank() || registryPassword.isBlank()) {
            return "";
        }
        String uri = publishUrl + LOGIN_PATH + URLEncoder.encode(registryUsername, StandardCharsets.UTF_8);
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("_id", "org.couchdb.user:" + registryUsername);
        payload.put("name", registryUsername);
        payload.put("password", registryPassword);
        payload.put("type", "user");
        payload.putArray("roles");
        payload.put("date", Instant.now().toString());
        HttpResponse response;
        try {
            response = send(uri, writeJson(payload), "", LOGIN_TIMEOUT);
        } catch (LocalizedDomainException e) {
            log.warn("npm login is unreachable: status=0");
            return "";
        }
        if (response.status() < 200 || response.status() >= 300) {
            log.warn("npm login rejected: status={}", response.status());
            return "";
        }
        String token = "";
        try {
            token = objectMapper.readTree(response.body()).path("token").asText("");
        } catch (IOException e) {
            log.warn("npm login returned an unreadable body");
        }
        if (token.isBlank()) {
            log.warn("npm login returned no token");
            return "";
        }
        tokenCache.set(new CachedToken(token, System.currentTimeMillis() + TOKEN_TTL_MILLIS));
        return token;
    }

    private HttpResponse send(String uri, String json, String authorization, Duration timeout) {
        try {
            // 写请求单独建客户端：不重定向（PUT 被 302 会静默变成 GET）、120s 读超时、
            // 不沿用元数据 GET 的短预算，也不让大包体经过 WebClient 的 JSON 编解码缓冲。
            java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                    .connectTimeout(CONNECT_TIMEOUT)
                    .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                    .build();
            java.net.http.HttpRequest.Builder builder = java.net.http.HttpRequest.newBuilder(URI.create(uri))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
            if (!authorization.isBlank()) {
                builder.header("Authorization", authorization);
            }
            java.net.http.HttpResponse<String> response = client.send(builder.build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new HttpResponse(response.statusCode(), response.body());
        } catch (IOException e) {
            log.warn("npm registry write failed: errorType={}", e.getClass().getSimpleName());
            throw new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE,
                    Map.of("registryHost", hostOfPublishRegistry(), "retryable", true));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE,
                    Map.of("registryHost", hostOfPublishRegistry(), "retryable", true));
        }
    }

    private void handlePublishResponse(HttpResponse response, String packageName, String version) {
        int status = response.status();
        if (status >= 200 && status < 300) {
            log.info("Plugin package published: name={}, version={}, status={}", packageName, version, status);
            return;
        }
        log.warn("npm registry rejected the publication: status={}, name={}, version={}",
                status, packageName, version);
        // Nexus 托管仓库 writePolicy=ALLOW_ONCE（Disable redeploy）对同版本重发返回
        // 400 + "Repository does not allow updating assets"；与 Artifactory 的 403 文案同理，
        // 归一为 PLUGIN_CONFLICT_VERSION_EXISTS，由 worker 按已上架收敛。
        if (status == 409 || ((status == 400 || status == 403) && looksLikeDuplicate(response.body()))) {
            throw new DomainConflictException("plugin.error.versionExists", CONFLICT, Map.of(
                    "packageName", packageName, "version", version, "status", status));
        }
        // Nexus 3.77+ Community Edition 在管理员接受 EULA 前，所有上传/下载都返回 403，
        // 正文是 EULA 提示而不是凭据/权限问题；归为发布失败，避免误报成"没有权限读取"。
        if (status == 403 && looksLikeEulaNotAccepted(response.body())) {
            throw publishFailed("registry EULA has not been accepted", status);
        }
        if (status == 401 || status == 403) {
            throw new DomainBadGatewayException("plugin.error.npmUnauthorized", UNAUTHORIZED,
                    Map.of("packageName", packageName, "status", status));
        }
        if (status >= 500) {
            throw new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE, Map.of(
                    "registryHost", hostOfPublishRegistry(), "retryable", true, "status", status));
        }
        throw publishFailed("registry rejected the publication document", status);
    }

    /**
     * 有些私服（Artifactory 一类）用 {@code 403 + cannot overwrite} 表达"该版本已存在"，
     * 与"没权限"共用一个状态码；只看正文里的措辞区分——判错方向的代价分别是
     * "把可收敛的重复发当成凭据故障停机"和"把越权当冲突再 view 一次"，后者更好收场。
     */
    private static boolean looksLikeDuplicate(String body) {
        if (body == null) {
            return false;
        }
        String lower = body.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("already exist")
                || lower.contains("already publish")
                || lower.contains("cannot overwrite")
                || lower.contains("not permitted to overwrite")
                || lower.contains("does not allow updating assets")
                || lower.contains("overwrite")
                || lower.contains("e409")
                || lower.contains("conflict");
    }

    private static boolean looksLikeEulaNotAccepted(String body) {
        return body != null && body.toLowerCase(java.util.Locale.ROOT).contains("end user license agreement");
    }

    private LocalizedDomainException publishFailed(String reason, int status) {
        return new DomainBadGatewayException("plugin.error.registryPublishFailed", PUBLISH_FAILED, Map.of(
                "status", status,
                "retryable", false,
                "reason", reason));
    }

    private String writeJson(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (IOException e) {
            throw new IllegalStateException("failed to serialize the publish document", e);
        }
    }

    private static String sha512Base64(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            return Base64.getEncoder().encodeToString(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-512 is required for npm integrity", e);
        }
    }

    private record CachedToken(String value, long expiresAtMillis) {
    }

    private record HttpResponse(int status, String body) {
    }

    private JsonNode fetchDocument(String packageName) {
        String uri = registryUrl + "/" + encodePackageName(packageName);
        try {
            return httpClient.get(uri, JsonNode.class);
        } catch (HttpClientException e) {
            log.warn("npm registry request failed: status={}", e.getStatusCode());
            throw translate(e, packageName);
        } catch (RuntimeException e) {
            log.warn("npm registry request failed: errorType={}", e.getClass().getSimpleName());
            throw new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE,
                    Map.of("registryHost", hostOfRegistry(), "retryable", true));
        }
    }

    private LocalizedDomainException translate(HttpClientException e, String packageName) {
        int status = e.getStatusCode();
        if (status == 404) {
            return new DomainBadRequestException("plugin.error.npmPackageNotFound", PACKAGE_NOT_FOUND,
                    Map.of("packageName", packageName));
        }
        if (status == 401 || status == 403) {
            return new DomainBadGatewayException("plugin.error.npmUnauthorized", UNAUTHORIZED,
                    Map.of("packageName", packageName, "status", status));
        }
        return new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE,
                Map.of("registryHost", hostOfRegistry(), "retryable", true));
    }

    private void downloadVerified(String tarballUrl, Path target) {
        URI uri = URI.create(tarballUrl);
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE,
                    Map.of("registryHost", hostOfRegistry(), "retryable", false));
        }
        try {
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            // 二进制下载不走 WebClient 的 JSON 编解码（{@code byte[]} 会被当成 JSON base64），
            // 用 JDK HttpClient 保持零新依赖；任何网络异常都按"registry 不可达"处理，不重试掩盖。
            java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
                    .build();
            // 读取侧强制匿名只读（PRD v2.22 §6.2 / design §11.4）：tarball 下载绝不携带任何
            // Authorization 头；服务账号账密只用于写入（publish），不用于读取。
            java.net.http.HttpRequest.Builder builder = java.net.http.HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(120))
                    .GET();
            java.net.http.HttpResponse<Path> response = client.send(builder.build(),
                    java.net.http.HttpResponse.BodyHandlers.ofFile(target));
            int status = response.statusCode();
            if (status == 401 || status == 403) {
                throw new DomainBadGatewayException("plugin.error.npmUnauthorized", UNAUTHORIZED,
                        Map.of("packageName", "", "status", status));
            }
            if (status == 404) {
                throw new DomainBadRequestException("plugin.error.npmPackageNotFound", PACKAGE_NOT_FOUND,
                        Map.of("packageName", "", "version", ""));
            }
            if (status < 200 || status >= 300) {
                throw new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE,
                    Map.of("registryHost", hostOfRegistry(), "retryable", true));
            }
        } catch (IOException e) {
            throw new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE,
                    Map.of("registryHost", hostOfRegistry(), "retryable", true));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE,
                    Map.of("registryHost", hostOfRegistry(), "retryable", true));
        }
    }

    private void verifyIntegrity(String expectedIntegrity, String expectedShasum, byte[] bytes,
                                 String actualSha512Hex) {
        if (expectedIntegrity != null && expectedIntegrity.startsWith("sha512-")) {
            String expected = expectedIntegrity.substring("sha512-".length());
            String actual = Base64.getEncoder().encodeToString(unhex(actualSha512Hex));
            if (!expected.equals(actual)) {
                throw integrityMismatch();
            }
            return;
        }
        if (expectedShasum != null && !expectedShasum.isBlank()) {
            String actualShasum = sha1Hex(bytes);
            if (!expectedShasum.equalsIgnoreCase(actualShasum)) {
                throw integrityMismatch();
            }
        }
    }

    /**
     * 下载字节与 registry 声明的 {@code dist.integrity} 不一致：属于供应链异常，
     * 按"包内容与声明不符"的既有码终态处理，并告警（不重试、不静默通过）。
     */
    private LocalizedDomainException integrityMismatch() {
        log.error("Downloaded npm tarball does not match the published dist.integrity");
        return new DomainBadRequestException("plugin.error.packageNameMismatch", "PLUGIN_VALIDATION_VERSION_MISMATCH", Map.of("reason", "integrity"));
    }

    private byte[] unhex(String hex) {
        int length = hex.length();
        byte[] result = new byte[length / 2];
        for (int i = 0; i < result.length; i++) {
            result[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return result;
    }

    private String sha1Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest(bytes);
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(String.format("%02x", value & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 is required for npm shasum verification", e);
        }
    }

    private String resolveVersion(JsonNode document, String selector, String packageName) {
        JsonNode versions = document.path("versions");
        if (versions.path(selector).isObject()) {
            return selector;
        }
        JsonNode distTags = document.path("dist-tags");
        String fromTag = distTags.path(selector).isTextual() ? distTags.path(selector).asText() : null;
        if (fromTag != null && versions.path(fromTag).isObject()) {
            return fromTag;
        }
        throw new DomainBadRequestException("plugin.error.npmPackageNotFound", PACKAGE_NOT_FOUND,
                Map.of("packageName", packageName, "version", selector));
    }

    private NpmPackageMetadata toMetadata(String packageName, String version, JsonNode document) {
        JsonNode versionNode = document.path("versions").path(version);
        Map<String, String> distTags = new LinkedHashMap<>();
        JsonNode distTagsNode = document.path("dist-tags");
        distTagsNode.fieldNames().forEachRemaining(name ->
                distTags.put(name, distTagsNode.path(name).asText("")));
        Map<String, String> engines = new LinkedHashMap<>();
        JsonNode enginesNode = versionNode.path("engines");
        enginesNode.fieldNames().forEachRemaining(name ->
                engines.put(name, enginesNode.path(name).asText("")));
        List<String> dependencies = new ArrayList<>();
        versionNode.path("dependencies").fieldNames().forEachRemaining(dependencies::add);
        String tarballUrl = versionNode.path("dist").path("tarball").asText("");
        String integrity = versionNode.path("dist").path("integrity").asText(null);
        String shasum = versionNode.path("dist").path("shasum").asText(null);
        return new NpmPackageMetadata(packageName, version, distTags, tarballUrl,
                integrity == null ? shasum : integrity, engines, dependencies);
    }

    private String highestStableVersion(JsonNode versions) {
        String highest = null;
        var names = versions.fieldNames();
        while (names.hasNext()) {
            String candidate = names.next();
            if (isPrerelease(candidate)) {
                continue;
            }
            if (highest == null || compareSemver(candidate, highest) > 0) {
                highest = candidate;
            }
        }
        return highest;
    }

    private static boolean isPrerelease(String version) {
        if (version == null) {
            return false;
        }
        int plus = version.indexOf('+');
        String core = plus >= 0 ? version.substring(0, plus) : version;
        return core.indexOf('-') >= 0;
    }

    private static boolean isRangeOrTag(String version) {
        return version == null || version.isBlank()
                || version.chars().anyMatch(c -> c == '^' || c == '~' || c == '*' || c == '>' || c == '<'
                || c == '|' || Character.isWhitespace(c))
                || "latest".equals(version) || "next".equals(version) || "beta".equals(version);
    }

    /** 语义化版本比较（仅用于在版本表里挑最高的非预发布版本，不做范围求解）。 */
    private static int compareSemver(String left, String right) {
        int[] leftParts = numericCore(left);
        int[] rightParts = numericCore(right);
        for (int i = 0; i < 3; i++) {
            int comparison = Integer.compare(leftParts[i], rightParts[i]);
            if (comparison != 0) {
                return comparison;
            }
        }
        return 0;
    }

    private static int[] numericCore(String version) {
        String core = version.split("[+-]", 2)[0];
        String[] segments = core.split("\\.");
        int[] parts = new int[3];
        for (int i = 0; i < 3; i++) {
            if (i < segments.length) {
                try {
                    parts[i] = Integer.parseInt(segments[i]);
                } catch (NumberFormatException e) {
                    parts[i] = 0;
                }
            }
        }
        return parts;
    }

    private static String encodePackageName(String packageName) {
        if (packageName == null || packageName.isBlank()) {
            throw new IllegalArgumentException("packageName must not be blank");
        }
        return URLEncoder.encode(packageName, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String hostOfRegistry() {
        return hostOf(registryUrl);
    }

    private String hostOfPublishRegistry() {
        return hostOf(publishUrl);
    }

    private static String hostOf(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? "" : host;
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * 组装写入凭据的 HTTP Basic Auth 头（design §3.3：{@code Authorization: Basic base64(username:password)}）。
     *
     * <p>用户名与密码必须同时非空，任一为空即视为未配置写凭据并返回空串。写入凭据只用于
     * publish 请求头；绝不出现在日志、错误信息、索引、URL 或提交快照里，读取侧始终匿名。
     */
    private String authorizationHeaderValue() {
        if (registryUsername.isBlank() || registryPassword.isBlank()) {
            return "";
        }
        String credentials = registryUsername + ":" + registryPassword;
        return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }
}
