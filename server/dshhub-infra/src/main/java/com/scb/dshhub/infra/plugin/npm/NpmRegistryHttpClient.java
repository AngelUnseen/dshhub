package com.scb.dshhub.infra.plugin.npm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;
import com.scb.dshhub.domain.shared.exception.DomainBadGatewayException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.infra.http.HttpClient;
import com.scb.dshhub.infra.http.HttpClientException;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

/**
 * npm registry 代发客户端（design §4.1 / §4.2 / §9.1）。
 *
 * <p>当前生产路径只使用代发能力（{@link #publish}）：元数据读取与 tarball 下载均无调用方，
 * 已从本客户端移除；对外分发来源由本地库状态决定，不再回查私服。
 *
 * <p>{@link #publish} 走 npm 客户端同一条写协议（{@code PUT /{name}} + 内联
 * {@code _attachments}），因此 Nexus / Artifactory / 自研私服<b>共用一份实现</b>：
 * 差别只在地址前缀、鉴权方式与"重复发布"的状态码，三点都在下面按注册表能力收敛，而不是各写一套。
 *
 * <p>读写分离：{@code registry-url} 本客户端只用于校验非空以及生成发布文档里的
 * {@code dist.tarball}（对外安装方下载地址）；{@code publish-url} 是写入口
 * （Nexus {@code npm-hosted}），{@link #publish} 与令牌登录只打这里。
 * {@code publish-url} 留空时回退到 {@code registry-url}，兼容单仓库私服（如未拆分的 Verdaccio）。
 *
 * <p>写鉴权（§3.3）：优先用配置的静态令牌（{@code Bearer}），否则先试 {@code Basic}
 * 账号密码——Nexus / Artifactory / Verdaccio 都接受它；若私服只认令牌（{@code 401}），
 * 再走 {@code npm login} 等价的一次交换（{@code PUT /-/user/org.couchdb.user:<user>}）拿令牌重试一次，
 * 令牌按 TTL 缓存。账号密码只落在请求头里，不进日志、错误信息、索引或提交快照。
 *
 * <p>registry 地址为空时所有调用 fail closed：不猜默认值、不静默降级到公网 npm。
 */
@Component
public class NpmRegistryHttpClient {

    private static final Logger log = LoggerFactory.getLogger(NpmRegistryHttpClient.class);

    private static final String UNAUTHORIZED = "PLUGIN_NPM_UNAUTHORIZED";
    private static final String UNREACHABLE = "PLUGIN_NPM_REGISTRY_UNREACHABLE";
    private static final String PUBLISH_FAILED = "PLUGIN_NPM_REGISTRY_PUBLISH_FAILED";
    private static final String CONFLICT = "PLUGIN_CONFLICT_VERSION_EXISTS";

    /**
     * {@code npm login} 的 legacy 端点；Nexus / Artifactory / Verdaccio 均实现。
     */
    private static final String LOGIN_PATH = "/-/user/org.couchdb.user:";
    /**
     * 代发是「一次 PUT 内联整包」，读超时不能沿用元数据 GET 的 15s。
     */
    private static final Duration PUBLISH_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration LOGIN_TIMEOUT = Duration.ofSeconds(15);
    /**
     * 令牌缓存有效期刻意短于私服自身 TTL：过期重登一次，代价远小于拿失效令牌连续发包。
     */
    private static final long TOKEN_TTL_MILLIS = Duration.ofMinutes(30).toMillis();

    /**
     * 公开读入口（Nexus npm-group）：仅用于生成发布文档里的 {@code dist.tarball}。
     */
    private final HttpClient httpClient;
    private final String registryUrl;
    /**
     * 写入口（Nexus npm-hosted）：代发 PUT 与令牌登录的基址；留空时回退 registryUrl。
     */
    private final String publishUrl;
    private final String registryUsername;
    private final String registryPassword;
    private final String registryToken;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicReference<CachedToken> tokenCache = new AtomicReference<>();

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
        this.registryUsername = registryUsername == null ? "" : registryUsername;
        this.registryPassword = registryPassword == null ? "" : registryPassword;
        this.registryToken = registryToken == null ? "" : registryToken.trim();
    }

    private static String normalizeBaseUrl(String url) {
        String trimmed = url == null ? "" : url.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    /**
     * 校验发布通道地址已配置，未配置时直接抛 {@code PLUGIN_NPM_REGISTRY_UNREACHABLE}（fail closed）。
     */
    public void requireConfigured() {
        if (publishUrl.isBlank() || registryUrl.isBlank()) {
            throw new DomainUnavailableException("plugin.error.npmRegistryUnreachable", UNREACHABLE,
                    Map.of("registryHost", "", "retryable", false));
        }
    }

    /**
     * 代发私服：把暂存的 tarball 以 npm 客户端同一条写协议推到 registry。
     */
    public void publish(Path tarball, String packageName, String version) {
        requireConfigured();
        if (packageName == null || packageName.isBlank() || version == null || version.isBlank()) {
            throw publishFailed("package coordinate is incomplete", 0);
        }
        if (tarball == null || !Files.isRegularFile(tarball)) {
            throw publishFailed("staged tarball is missing", 0);
        }
        String body = NpmPublishDocument
                .fromStagedTarball(tarball, packageName, version, registryUrl)
                .toJson();
        String uri = publishUrl + "/" + encodePackageName(packageName);

        HttpResponse response = publishPackage(uri, body, authHeaderValue(), PUBLISH_TIMEOUT);
        if (response.status() == 401) {
            // 只认 Basic 的私服第一次就成功；只认令牌的私服在这里用账号密码换令牌重试一次。
            String token = loginAndCache();
            if (!token.isBlank()) {
                response = publishPackage(uri, body, "Bearer " + token, PUBLISH_TIMEOUT);
            }
        }
        handlePublishResponse(response, packageName, version);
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
            response = publishPackage(uri, writeJson(payload), "", LOGIN_TIMEOUT);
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

    private HttpResponse publishPackage(String uri, String json, String authorization, Duration timeout) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
        if (!authorization.isBlank()) {
            headers.set(HttpHeaders.AUTHORIZATION, authorization);
        }
        try {
            // 非 2xx 由 WebClientHttpClient 以 HttpClientException 带状态码与响应体抛出，
            // 这里转成 HttpResponse 交给发布失败分类；网络/超时失败（status=0）按不可达重试。
            String body = httpClient.put(uri, json, headers, timeout, String.class);
            return new HttpResponse(200, body == null ? "" : body);
        } catch (HttpClientException e) {
            if (e.getStatusCode() > 0) {
                return new HttpResponse(e.getStatusCode(), e.getResponseBody() == null ? "" : e.getResponseBody());
            }
            log.warn("npm registry write failed: errorType={}", e.getClass().getSimpleName());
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

    private String writeJson(ObjectNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (IOException e) {
            throw new IllegalStateException("failed to serialize the npm login payload", e);
        }
    }

    private record CachedToken(String value, long expiresAtMillis) {
    }

    private record HttpResponse(int status, String body) {
    }

    private static String encodePackageName(String packageName) {
        if (packageName == null || packageName.isBlank()) {
            throw new IllegalArgumentException("packageName must not be blank");
        }
        return URLEncoder.encode(packageName, StandardCharsets.UTF_8).replace("+", "%20");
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
