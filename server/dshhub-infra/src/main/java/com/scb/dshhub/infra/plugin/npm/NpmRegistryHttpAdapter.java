package com.scb.dshhub.infra.plugin.npm;

import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;

import com.scb.dshhub.domain.shared.exception.DomainBadGatewayException;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;


import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.fasterxml.jackson.databind.JsonNode;
import com.scb.dshhub.domain.plugin.source.NpmPackageMetadata;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.source.RegistryProbe;
import com.scb.dshhub.domain.plugin.source.TarballRef;
import com.scb.dshhub.infra.http.HttpClient;
import com.scb.dshhub.infra.http.HttpClientException;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * npm registry 出站适配器（design §4.1 / §4.2 / §9.1）。
 *
 * <p>三条硬约束：
 * <ol>
 *   <li>{@link #resolveLatest(String)} 是<b>提交时刻唯一</b>的版本解析入口，成功后版本立即冻结进
 *       {@code source_payload}，后续链路只调 {@link #downloadTarball(String, String, Path)}；</li>
 *   <li>{@link #downloadTarball} 只接受<b>精确版本</b>（不接受 range / dist-tag），并校验
 *       {@code dist.integrity}——否则"扫的字节"与"上游以为的字节"可能不是同一份；</li>
 *   <li>{@link #publish} 依赖尚未裁决的私服行为（design §14.2 Q1），因此<b>不做降级、不做静默通过</b>：
 *       直接以稳定错误码失败，交由状态机落 {@code PUBLISH_FAILED}，绝不假装代发成功。</li>
 * </ol>
 *
 * <p>读取侧（元数据 GET 与 tarball 下载）强制匿名只读，绝不携带任何 Authorization 头
 * （PRD v2.22 §6.2 / design §11.4）；服务账号账密只用于写入请求头，不进日志 / 错误 / 提交快照。
 *
 * <p>registry 地址为空时所有调用 fail closed（design §14.2 Q1）：不猜默认值、不静默降级到
 * 公网 npm 或本地假地址。作为 Bean 时绑定 {@code pluginNpmHttpClient}；探测链路另有
 * {@code probeRegistryPort} 实例绑定专用短超时客户端，两者不可混用。
 */
@Component
public class NpmRegistryHttpAdapter implements NpmRegistryPort {

    private static final Logger log = LoggerFactory.getLogger(NpmRegistryHttpAdapter.class);

    private static final String PACKAGE_NOT_FOUND = "PLUGIN_NPM_PACKAGE_NOT_FOUND";
    private static final String UNAUTHORIZED = "PLUGIN_NPM_UNAUTHORIZED";
    private static final String UNREACHABLE = "PLUGIN_NPM_REGISTRY_UNREACHABLE";
    private static final String PRERELEASE_ONLY = "PLUGIN_NPM_PRERELEASE_ONLY";
    private static final String PUBLISH_FAILED = "PLUGIN_NPM_REGISTRY_PUBLISH_FAILED";

    private final HttpClient httpClient;
    private final String registryUrl;
    private final String registryUsername;
    private final String registryPassword;

    public NpmRegistryHttpAdapter(
            @Qualifier("pluginNpmHttpClient") HttpClient httpClient,
            @Value("${dshhub.plugin.npm.registry-url:}") String registryUrl,
            @Value("${dshhub.plugin.npm.registry-username:}") String registryUsername,
            @Value("${dshhub.plugin.npm.registry-password:}") String registryPassword) {
        this.httpClient = httpClient;
        String trimmed = registryUrl == null ? "" : registryUrl.trim();
        this.registryUrl = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        // 只做 null 归一化，不去 trim 用户名/密码：密码中的空格可能是有意设置的。
        this.registryUsername = registryUsername == null ? "" : registryUsername;
        this.registryPassword = registryPassword == null ? "" : registryPassword;
    }

    /** registry 地址未配置时一律 fail closed：不猜默认值、不静默降级到公网 npm。 */
    public boolean isConfigured() {
        return !registryUrl.isBlank();
    }

    /**
     * 能力声明：能不能把 tarball 代发到私服。
     *
     * <p>预检 zip/git 来源时先问这一句——它们的含义是「用户传包，平台代发」，私服没配就直接
     * 503 {@code PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED}，而不是先受理再在扫描阶段炸。
     * 默认实现恒 {@code false}（接口保守），这里必须按真实配置覆写，否则闸门永远关着。
     */
    @Override
    public boolean supportsPublication() {
        return isConfigured();
    }

    private void requireConfigured() {
        if (!isConfigured()) {
            throw npmError(UNREACHABLE, Map.of("registryHost", "", "retryable", false));
        }
    }

    @Override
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
    @Override
    public NpmPackageMetadata resolveLatest(String packageName) {
        requireConfigured();
        JsonNode document = fetchDocument(packageName);
        JsonNode distTags = document.path("dist-tags");
        String latest = distTags.path("latest").isTextual() ? distTags.path("latest").asText() : null;
        if (latest != null && !isPrerelease(latest)) {
            return toMetadata(packageName, latest, document);
        }
        String highestStable = highestStableVersion(document.path("versions"));
        if (highestStable == null) {
            throw npmError(PRERELEASE_ONLY, Map.of(
                    "packageName", packageName,
                    "latestPrerelease", latest == null ? "" : latest));
        }
        return toMetadata(packageName, highestStable, document);
    }

    @Override
    public TarballRef downloadTarball(String packageName, String version, Path target) {
        requireConfigured();
        if (version == null || version.isBlank() || isRangeOrTag(version)) {
            throw new IllegalArgumentException("tarball download requires an exact frozen version");
        }
        JsonNode document = fetchDocument(packageName);
        JsonNode versions = document.path("versions");
        JsonNode versionNode = versions.path(version);
        if (!versionNode.isObject()) {
            throw npmError(PACKAGE_NOT_FOUND, Map.of("packageName", packageName, "version", version));
        }
        String tarballUrl = versionNode.path("dist").path("tarball").asText(null);
        if (tarballUrl == null || tarballUrl.isBlank()) {
            throw npmError(UNREACHABLE, Map.of("registryHost", hostOfRegistry(), "retryable", true));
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
     * 代发私服：私服选型与"同版本重复发布"语义尚未裁决（design §14.2 Q1），
     * 因此本期 fail closed——不猜 2xx、不静默跳过。调用方据此落 {@code PUBLISH_FAILED}。
     */
    @Override
    public void publish(Path tarball, String packageName, String version) {
        throw npmError(PUBLISH_FAILED, Map.of(
                "status", 0,
                "attempt", 0,
                "maxAttempts", 0,
                "retryable", false));
    }

    @Override
    public RegistryProbe probeAnonymousRead() {
        if (!isConfigured()) {
            return RegistryProbe.failed(UNREACHABLE);
        }
        String probeUri = registryUrl + "/-/ping";
        try {
            JsonNode ignored = httpClient.get(probeUri, JsonNode.class);
            return RegistryProbe.ok(200);
        } catch (HttpClientException e) {
            if (e.getStatusCode() == 404) {
                // registry 未实现 /-/ping 不代表不允许匿名读；退化为读一个不存在的包名探测授权态。
                return probePackageEndpoint();
            }
            return RegistryProbe.failed(e.getStatusCode() == 0 ? UNREACHABLE : UNAUTHORIZED);
        } catch (RuntimeException e) {
            return RegistryProbe.failed(UNREACHABLE);
        }
    }

    private RegistryProbe probePackageEndpoint() {
        try {
            httpClient.get(registryUrl + "/dshhub-probe-nonexistent-package", JsonNode.class);
            return RegistryProbe.ok(200);
        } catch (HttpClientException e) {
            if (e.getStatusCode() == 404) {
                return RegistryProbe.ok(404);
            }
            return RegistryProbe.failed(e.getStatusCode() == 0 ? UNREACHABLE : UNAUTHORIZED);
        } catch (RuntimeException e) {
            return RegistryProbe.failed(UNREACHABLE);
        }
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
            throw npmError(UNREACHABLE, Map.of("registryHost", hostOfRegistry(), "retryable", true));
        }
    }

    private LocalizedDomainException translate(HttpClientException e, String packageName) {
        int status = e.getStatusCode();
        if (status == 404) {
            return npmError(PACKAGE_NOT_FOUND, Map.of("packageName", packageName));
        }
        if (status == 401 || status == 403) {
            return npmError(UNAUTHORIZED, Map.of("packageName", packageName, "status", status));
        }
        return npmError(UNREACHABLE, Map.of("registryHost", hostOfRegistry(), "retryable", true));
    }

    private LocalizedDomainException npmError(String errorCode, Map<String, Object> details) {
        // 状态由异常类型决定：包不存在是调用方的输入问题（400），我方凭据被拒是上游 502，
        // 连不上是 503（可稍后重试）。details 只放机器可读上下文，不再自带 guidance 表。
        String messageCode = i18nKeyFor(errorCode);
        return switch (errorCode) {
            case PACKAGE_NOT_FOUND -> new DomainBadRequestException(messageCode, errorCode, details);
            case UNAUTHORIZED -> new DomainBadGatewayException(messageCode, errorCode, details);
            default -> new DomainUnavailableException(messageCode, errorCode, details);
        };
    }

    private String i18nKeyFor(String errorCode) {
        return switch (errorCode) {
            case PACKAGE_NOT_FOUND -> "plugin.error.npmPackageNotFound";
            case UNAUTHORIZED -> "plugin.error.npmUnauthorized";
            case UNREACHABLE -> "plugin.error.npmRegistryUnreachable";
            case PRERELEASE_ONLY -> "plugin.error.npmPrereleaseOnly";
            default -> "plugin.error.registryPublishFailed";
        };
    }

    private void downloadVerified(String tarballUrl, Path target) {
        URI uri = URI.create(tarballUrl);
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw npmError(UNREACHABLE, Map.of("registryHost", hostOfRegistry(), "retryable", false));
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
                throw npmError(UNAUTHORIZED, Map.of("packageName", "", "status", status));
            }
            if (status == 404) {
                throw npmError(PACKAGE_NOT_FOUND, Map.of("packageName", "", "version", ""));
            }
            if (status < 200 || status >= 300) {
                throw npmError(UNREACHABLE, Map.of("registryHost", hostOfRegistry(), "retryable", true));
            }
        } catch (IOException e) {
            throw npmError(UNREACHABLE, Map.of("registryHost", hostOfRegistry(), "retryable", true));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw npmError(UNREACHABLE, Map.of("registryHost", hostOfRegistry(), "retryable", true));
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
        throw npmError(PACKAGE_NOT_FOUND, Map.of("packageName", packageName, "version", selector));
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

    static boolean isPrerelease(String version) {
        if (version == null) {
            return false;
        }
        int plus = version.indexOf('+');
        String core = plus >= 0 ? version.substring(0, plus) : version;
        return core.indexOf('-') >= 0;
    }

    static boolean isRangeOrTag(String version) {
        return version == null || version.isBlank()
                || version.chars().anyMatch(c -> c == '^' || c == '~' || c == '*' || c == '>' || c == '<'
                || c == '|' || Character.isWhitespace(c))
                || "latest".equals(version) || "next".equals(version) || "beta".equals(version);
    }

    /** 语义化版本比较（仅用于在版本表里挑最高的非预发布版本，不做范围求解）。 */
    static int compareSemver(String left, String right) {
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

    static String encodePackageName(String packageName) {
        if (packageName == null || packageName.isBlank()) {
            throw new IllegalArgumentException("packageName must not be blank");
        }
        return URLEncoder.encode(packageName, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String hostOfRegistry() {
        try {
            String host = URI.create(registryUrl).getHost();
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
    String authorizationHeaderValue() {
        if (registryUsername.isBlank() || registryPassword.isBlank()) {
            return "";
        }
        String credentials = registryUsername + ":" + registryPassword;
        return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }
}
