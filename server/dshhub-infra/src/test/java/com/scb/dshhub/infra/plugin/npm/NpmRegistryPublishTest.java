package com.scb.dshhub.infra.plugin.npm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.infra.http.HttpClient;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.util.MultiValueMap;

/**
 * 代发（{@code npm publish}）协议契约：发布文档形状、写鉴权、以及"私服差异"三点收敛。
 *
 * <p>用进程内 HTTP Server 而不是 mock：发布走的是适配器内部的 JDK HttpClient（与 tarball
 * 下载同一套理由），只有抓到真实请求才能证明 PUT 方法、路径、Authorization 头与文档内容；
 * mock 一层的测试会把"请求根本没发出去"这类故障重新漏回去。
 *
 * <p>三类私服差异在这里都有对应用例：地址前缀（构造 adapter 时传入即可）、鉴权方式
 * （Basic / 只认令牌时的一次登录交换）、重复发布的状态码（409 与 403+cannot overwrite）。
 */
class NpmRegistryPublishTest {

    private static final String PACKAGE_NAME = "@scope/demo";
    private static final String VERSION = "1.0.0";
    private static final String PACKAGE_JSON = """
            {"name":"@scope/demo","version":"1.0.0","description":"demo plugin",
             "engines":{"dsh":">=0.6.0"},"dependencies":{"left-pad":"1.3.0"}}
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    private HttpServer registry;
    private final List<Request> publishRequests = new CopyOnWriteArrayList<>();
    private final List<String> loginRequests = new CopyOnWriteArrayList<>();
    private volatile int publishStatus;
    private volatile String publishBody;
    private volatile boolean requireBearer;
    private volatile int loginStatus;
    private volatile String loginBody;

    @BeforeEach
    void setUp() throws IOException {
        publishStatus = 201;
        publishBody = "";
        requireBearer = false;
        loginStatus = 201;
        loginBody = "{\"ok\":\"user created\",\"token\":\"tok-login\"}";
        registry = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        registry.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            if (path.startsWith("/-/user/")) {
                loginRequests.add(body);
                respond(exchange, loginStatus, loginBody);
                return;
            }
            publishRequests.add(new Request(exchange.getRequestMethod(),
                    exchange.getRequestURI().getRawPath(), authorization, body));
            if (requireBearer && (authorization == null || !authorization.startsWith("Bearer "))) {
                respond(exchange, 401, "{\"error\":\"unauthorized\"}");
                return;
            }
            respond(exchange, publishStatus, publishBody);
        });
        registry.start();
    }

    @AfterEach
    void tearDown() {
        if (registry != null) {
            registry.stop(0);
        }
    }

    @Test
    @DisplayName("publish PUTs the npm document with the tarball inlined and Basic credentials")
    void publishSendsNpmDocument() throws Exception {
        Path tarball = tarball();
        byte[] bytes = Files.readAllBytes(tarball);

        adapter("svc-user", "svc-password").publish(tarball, PACKAGE_NAME, VERSION);

        assertThat(publishRequests).hasSize(1);
        Request request = publishRequests.get(0);
        assertThat(request.method()).isEqualTo("PUT");
        assertThat(request.rawPath()).isEqualTo("/%40scope%2Fdemo");
        assertThat(decodedBasic(request.authorization())).isEqualTo("svc-user:svc-password");

        JsonNode document = objectMapper.readTree(request.body());
        assertThat(document.path("_id").asText()).isEqualTo(PACKAGE_NAME);
        assertThat(document.path("dist-tags").path("latest").asText()).isEqualTo(VERSION);
        assertThat(document.path("description").asText()).isEqualTo("demo plugin");

        JsonNode published = document.path("versions").path(VERSION);
        assertThat(published.path("name").asText()).isEqualTo(PACKAGE_NAME);
        assertThat(published.path("engines").path("dsh").asText()).isEqualTo(">=0.6.0");
        assertThat(published.path("dependencies").path("left-pad").asText()).isEqualTo("1.3.0");

        String fileName = "demo-1.0.0.tgz";
        JsonNode attachment = document.path("_attachments").path(fileName);
        assertThat(attachment.path("length").asInt()).isEqualTo(bytes.length);
        assertThat(Base64.getDecoder().decode(attachment.path("data").asText())).isEqualTo(bytes);

        JsonNode dist = published.path("dist");
        assertThat(dist.path("tarball").asText())
                .isEqualTo(baseUrl() + "/%40scope%2Fdemo/-/" + fileName);
        assertThat(dist.path("integrity").asText()).startsWith("sha512-");
        assertThat(dist.path("shasum").asText()).hasSize(40);
    }

    @Test
    @DisplayName("a duplicate version (409) surfaces as PLUGIN_CONFLICT_VERSION_EXISTS for the worker to converge")
    void publishDuplicateIsConflict() throws Exception {
        publishStatus = 409;
        publishBody = "{\"error\":\"this package is already present\"}";

        assertThatThrownBy(() -> adapter("svc-user", "svc-password").publish(tarball(), PACKAGE_NAME, VERSION))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.errorCode()).isEqualTo("PLUGIN_CONFLICT_VERSION_EXISTS"));
    }

    @Test
    @DisplayName("registries that answer 403 + cannot overwrite mean the same duplicate, not a credential problem")
    void publishForbiddenOverwriteIsConflict() throws Exception {
        publishStatus = 403;
        publishBody = "{\"errors\":[{\"message\":\"Not permitted to overwrite 'demo'\"}]}";

        assertThatThrownBy(() -> adapter("svc-user", "svc-password").publish(tarball(), PACKAGE_NAME, VERSION))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.errorCode()).isEqualTo("PLUGIN_CONFLICT_VERSION_EXISTS"));
    }

    @Test
    @DisplayName("Nexus disable-redeploy rejects a duplicate with 400 'does not allow updating assets' and is a conflict")
    void publishNexusDisableRedeploy400IsConflict() throws Exception {
        publishStatus = 400;
        publishBody = "{\"error\":\"Repository does not allow updating assets: npm-hosted\"}";

        assertThatThrownBy(() -> adapter("svc-user", "svc-password").publish(tarball(), PACKAGE_NAME, VERSION))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.errorCode()).isEqualTo("PLUGIN_CONFLICT_VERSION_EXISTS"));
    }

    @Test
    @DisplayName("Nexus Community Edition 403 before EULA acceptance is a publish failure, not a credential problem")
    void publishNexusEulaNotAcceptedIsPublishFailed() throws Exception {
        publishStatus = 403;
        publishBody = "You must accept the End User License Agreement (EULA) before proceeding.";

        assertThatThrownBy(() -> adapter("svc-user", "svc-password").publish(tarball(), PACKAGE_NAME, VERSION))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.errorCode()).isEqualTo("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED"));
    }

    @Test
    @DisplayName("publish PUTs to publish-url while dist.tarball advertises the public read (group) URL")
    void publishTargetsPublishUrlAndAdvertisesReadUrlInTarball() throws Exception {
        String readUrl = "http://group.read.test/repository/npm-group/";
        NpmRegistryHttpClient client = new NpmRegistryHttpClient(new NoNetworkHttpClient(),
                readUrl, baseUrl(), "svc-user", "svc-password");

        client.publish(tarball(), PACKAGE_NAME, VERSION);

        assertThat(publishRequests).hasSize(1);
        assertThat(publishRequests.get(0).rawPath()).isEqualTo("/%40scope%2Fdemo");
        JsonNode document = objectMapper.readTree(publishRequests.get(0).body());
        assertThat(document.path("versions").path(VERSION).path("dist").path("tarball").asText())
                .isEqualTo("http://group.read.test/repository/npm-group/%40scope%2Fdemo/-/demo-1.0.0.tgz");
    }

    @Test
    @DisplayName("a blank publish-url falls back to registry-url so single-repository registries still publish")
    void publishBlankPublishUrlFallsBackToRegistryUrl() throws Exception {
        NpmRegistryHttpClient client = new NpmRegistryHttpClient(new NoNetworkHttpClient(),
                baseUrl(), "  ", "svc-user", "svc-password");

        client.publish(tarball(), PACKAGE_NAME, VERSION);

        assertThat(publishRequests).hasSize(1);
        assertThat(publishRequests.get(0).rawPath()).isEqualTo("/%40scope%2Fdemo");
    }

    @Test
    @DisplayName("when the registry only accepts npm tokens, publish logs in once and retries with the token")
    void publishFallsBackToTokenLogin() throws Exception {
        requireBearer = true;
        Path tarball = tarball();

        adapter("svc-user", "svc-password").publish(tarball, PACKAGE_NAME, VERSION);

        assertThat(loginRequests).hasSize(1);
        JsonNode login = objectMapper.readTree(loginRequests.get(0));
        assertThat(login.path("name").asText()).isEqualTo("svc-user");
        assertThat(login.path("password").asText()).isEqualTo("svc-password");

        assertThat(publishRequests).hasSize(2);
        assertThat(publishRequests.get(0).authorization()).startsWith("Basic ");
        assertThat(publishRequests.get(1).authorization()).isEqualTo("Bearer tok-login");
    }

    @Test
    @DisplayName("a rejected credential without account/password is PLUGIN_NPM_UNAUTHORIZED, not retryable")
    void publishWithoutCredentialsIsUnauthorized() throws Exception {
        requireBearer = true;

        assertThatThrownBy(() -> new NpmRegistryHttpClient(new NoNetworkHttpClient(),
                baseUrl(), "", "").publish(tarball(), PACKAGE_NAME, VERSION))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.errorCode()).isEqualTo("PLUGIN_NPM_UNAUTHORIZED"));
    }

    @Test
    @DisplayName("a 5xx keeps the retryable UNREACHABLE classification so the worker backs off")
    void publishServerErrorIsRetryable() throws Exception {
        publishStatus = 503;

        assertThatThrownBy(() -> adapter("svc-user", "svc-password").publish(tarball(), PACKAGE_NAME, VERSION))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_NPM_REGISTRY_UNREACHABLE");
                    assertThat(error.details()).containsEntry("retryable", true);
                });
    }

    @Test
    @DisplayName("a tarball without package.json fails closed before any network egress")
    void publishWithoutPackageJsonFailsBeforeEgress() throws Exception {
        Path tarball = emptyTarball();

        assertThatThrownBy(() -> adapter("svc-user", "svc-password").publish(tarball, PACKAGE_NAME, VERSION))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED");
                    assertThat(error.details()).containsEntry("retryable", false);
                });
        assertThat(publishRequests).isEmpty();
    }

    private NpmRegistryHttpClient adapter(String username, String password) {
        return new NpmRegistryHttpClient(new NoNetworkHttpClient(), baseUrl(), username, password);
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + registry.getAddress().getPort();
    }

    private static String decodedBasic(String authorization) {
        assertThat(authorization).startsWith("Basic ");
        return new String(Base64.getDecoder().decode(authorization.substring("Basic ".length())),
                StandardCharsets.UTF_8);
    }

    private Path tarball() throws IOException {
        return writeTarball("package/package.json", PACKAGE_JSON);
    }

    private Path emptyTarball() throws IOException {
        return writeTarball("package/README.md", "# demo");
    }

    private Path writeTarball(String entryName, String content) throws IOException {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        try (GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(sink);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            byte[] payload = content.getBytes(StandardCharsets.UTF_8);
            TarArchiveEntry entry = new TarArchiveEntry(entryName);
            entry.setSize(payload.length);
            tar.putArchiveEntry(entry);
            tar.write(payload);
            tar.closeArchiveEntry();
        }
        Path file = tempDir.resolve("demo-1.0.0.tgz");
        Files.write(file, sink.toByteArray());
        return file;
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] payload = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, payload.length == 0 ? -1 : payload.length);
        if (payload.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        } else {
            exchange.close();
        }
    }

    private record Request(String method, String rawPath, String authorization, String body) {
    }

    /** 发布链路不走注入的读客户端；这里只用于证明"发布不借道元数据 GET 通道"。 */
    private static final class NoNetworkHttpClient implements HttpClient {

        @Override
        public <T> T get(String uri, Class<T> responseType) {
            throw new UnsupportedOperationException("publish never reads metadata");
        }

        @Override
        public <T> T post(String uri, Object body, HttpHeaders headers, Class<T> responseType) {
            throw new UnsupportedOperationException("publish never POSTs");
        }

        @Override
        public <T> T postMultipart(String uri, MultiValueMap<String, Object> parts, Class<T> responseType) {
            throw new UnsupportedOperationException("publish never posts multipart");
        }

        @Override
        public <T> T postMultipart(String uri, MultiValueMap<String, Object> parts, HttpHeaders headers,
                                   Class<T> responseType) {
            throw new UnsupportedOperationException("publish never posts multipart");
        }

        @Override
        public boolean isHealthy(String healthUri) {
            return true;
        }
    }
}
