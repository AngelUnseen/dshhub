package com.scb.dshhub.infra.plugin.npm;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.source.TarballRef;
import com.scb.dshhub.infra.http.HttpClient;
import com.scb.dshhub.infra.http.WebClientHttpClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * QA 独立验证探针（fresh eyes）：不复用工程师的测试夹具，独立证明 T22 账密改造的核心契约。
 *
 * <p>覆盖四类证据：
 * <ol>
 *   <li>元数据 GET 匿名：用真实 WebClient + 进程内 HttpServer 抓真实请求头（工程师未覆盖该读路径）；</li>
 *   <li>tarball 下载匿名：内部 JDK HttpClient 路径抓包，并带 shasum 完整性校验走完整链路；</li>
 *   <li>Basic Auth 组装边界：UTF-8、特殊字符、空白凭据、明文不泄漏；</li>
 *   <li>publish fail-closed：抛稳定错误码且注入的 HttpClient 零调用（零网络出站）。</li>
 * </ol>
 */
class NpmRegistryHttpClientQaProbeTest {

    private static final String REGISTRY_URL = "http://registry.qa-probe.test";
    private static final byte[] TARBALL_BYTES = {9, 8, 7, 6, 5, 4, 3, 2, 1};

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    // ------------------------------------------------------------------
    // 1. 元数据 GET 匿名：真实 HTTP 抓包（工程师只测了 tarball 那条读路径）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("QA probe: resolveMetadata/resolveLatest send no Authorization header over real HTTP")
    void metadataGetIsAnonymousOverRealHttp() throws IOException {
        List<Map<String, List<String>>> capturedHeaders = new CopyOnWriteArrayList<>();
        HttpServer server = startServer(exchange -> {
            capturedHeaders.add(Map.copyOf(exchange.getRequestHeaders()));
            respond(exchange, metadataDocument("http://127.0.0.1:" + portOf(exchange) + "/ignored.tgz"),
                    MediaType.APPLICATION_JSON_VALUE);
        });
        try {
            WebClient webClient = WebClient.builder()
                    .clientConnector(new ReactorClientHttpConnector(
                            reactor.netty.http.client.HttpClient.create().followRedirect(false)))
                    .build();
            NpmRegistryHttpClient adapter = new NpmRegistryHttpClient(
                    new WebClientHttpClient(webClient),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    "svc-user", "svc-password");

            adapter.resolveMetadata("demo", "1.0.0");
            ReflectionTestUtils.invokeMethod(adapter, "resolveLatest", "demo");

            assertThat(capturedHeaders).hasSize(2);
            assertThat(capturedHeaders).allSatisfy(headers ->
                    assertThat(hasHeader(headers, "Authorization")).isFalse());
            // 顺带证明抓到的是真实请求而非空壳
            assertThat(capturedHeaders).allSatisfy(headers ->
                    assertThat(hasHeader(headers, "Accept")).isTrue());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("QA probe: metadata reads only ever call headerless get(), never header-bearing post()")
    void metadataReadsHaveNoHeaderBearingCodePath() throws IOException {
        RecordingHttpClient client = new RecordingHttpClient(objectMapper.readTree(metadataDocument("http://x/t.tgz")));
        NpmRegistryHttpClient adapter = new NpmRegistryHttpClient(
                client, REGISTRY_URL, "svc-user", "svc-password");

        adapter.resolveMetadata("demo", "1.0.0");
        ReflectionTestUtils.invokeMethod(adapter, "resolveLatest", "demo");

        // HttpClient#get 签名根本没有 header 参数；唯一能带 header 的 post/postMultipart 从未被调用，
        // 因此注入客户端这条读路径在结构上不存在携带凭据的可能。
        assertThat(client.calls()).hasSize(2).allSatisfy(call -> assertThat(call).startsWith("GET "));
    }

    // ------------------------------------------------------------------
    // 2. tarball 下载匿名：内部 JDK HttpClient 路径，独立抓包 + 完整性校验
    // ------------------------------------------------------------------

    @Test
    @DisplayName("QA probe: tarball download carries no Authorization even with credentials configured")
    void tarballDownloadIsAnonymous() throws IOException {
        List<Map<String, List<String>>> capturedHeaders = new CopyOnWriteArrayList<>();
        HttpServer server = startServer(exchange -> {
            capturedHeaders.add(Map.copyOf(exchange.getRequestHeaders()));
            respond(exchange, new String(TARBALL_BYTES, StandardCharsets.ISO_8859_1),
                    MediaType.APPLICATION_OCTET_STREAM_VALUE);
        });
        try {
            String tarballUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/demo-1.0.0.tgz";
            String json = "{\"name\":\"demo\",\"dist-tags\":{\"latest\":\"1.0.0\"},"
                    + "\"versions\":{\"1.0.0\":{\"dist\":{\"tarball\":\"" + tarballUrl
                    + "\",\"shasum\":\"" + sha1Hex(TARBALL_BYTES) + "\"}}}}";
            RecordingHttpClient client = new RecordingHttpClient(objectMapper.readTree(json));
            NpmRegistryHttpClient adapter = new NpmRegistryHttpClient(
                    client, REGISTRY_URL, "svc-user", "svc-password");

            Path target = tempDir.resolve("nested/demo-1.0.0.tgz");
            TarballRef ref = ReflectionTestUtils.invokeMethod(
                    adapter, "downloadTarball", "demo", "1.0.0", target);

            assertThat(Files.readAllBytes(target)).isEqualTo(TARBALL_BYTES);
            assertThat(ref.sizeBytes()).isEqualTo(TARBALL_BYTES.length);
            assertThat(capturedHeaders).isNotEmpty()
                    .allSatisfy(headers -> assertThat(hasHeader(headers, "Authorization")).isFalse());
            // 元数据 GET 也只走无 header 的 get()
            assertThat(client.calls()).containsExactly("GET " + REGISTRY_URL + "/demo");
        } finally {
            server.stop(0);
        }
    }

    // ------------------------------------------------------------------
    // 3. Basic Auth 组装边界
    // ------------------------------------------------------------------

    @Test
    @DisplayName("QA probe: Basic Auth encodes username:password in UTF-8 with colon/unicode preserved")
    void basicAuthEncodesCredentialsCorrectly() {
        assertDecoded("svc-user", "p@ss:word", "svc-user:p@ss:word");
        assertDecoded("服务账号", "密码123", "服务账号:密码123");
        assertDecoded("user", " spaced password ", "user: spaced password ");
        assertDecoded("a:b", "c", "a:b:c");
    }

    @Test
    @DisplayName("QA probe: any blank username/password yields empty header")
    void basicAuthIsEmptyForBlankCredentials() {
        String[][] cases = {
                {null, "pw"}, {"user", null}, {"", "pw"}, {"user", ""},
                {"   ", "pw"}, {"user", "   "}, {null, null}, {"", ""}, {"\t", " \n "}
        };
        for (String[] credentials : cases) {
            assertThat(headerFor(credentials[0], credentials[1]))
                    .as("username=[%s] password=[%s]", credentials[0], credentials[1])
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("QA probe: plaintext password never leaks outside the returned header value")
    void credentialsDoNotLeakOutsideHeader() {
        String password = "SuperSecret-LEAKCHECK-P@ss";
        NpmRegistryHttpClient adapter = new NpmRegistryHttpClient(
                new RecordingHttpClient(objectMapper.createObjectNode()), REGISTRY_URL, "svc-user", password);

        String header = ReflectionTestUtils.invokeMethod(adapter, "authorizationHeaderValue");
        assertThat(header).doesNotContain(password).doesNotContain("svc-user");
        assertThat(adapter.toString()).doesNotContain(password).doesNotContain("svc-user");

        LocalizedDomainException error = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> adapter.publish(tempDir.resolve("absent.tgz"), "demo", "1.0.0"),
                LocalizedDomainException.class);
        assertThat(error).isNotNull();
        assertThat(error.details().toString()).doesNotContain(password).doesNotContain("svc-user");
        assertThat(error.getMessage()).doesNotContain(password);
    }

    // ------------------------------------------------------------------
    // 4. publish 的前置失败必须在零网络出站下完成
    // ------------------------------------------------------------------

    @Test
    @DisplayName("QA probe: publish of a missing artifact fails before any outbound call")
    void publishFailsBeforeOutboundWhenArtifactIsMissing() {
        RecordingHttpClient client = new RecordingHttpClient(objectMapper.createObjectNode());
        NpmRegistryHttpClient adapter = new NpmRegistryHttpClient(
                client, REGISTRY_URL, "svc-user", "svc-password");

        assertThatThrownBy(() -> adapter.publish(tempDir.resolve("package.tgz"), "demo", "1.0.0"))
                .isInstanceOf(LocalizedDomainException.class)
                .satisfies(thrown -> {
                    LocalizedDomainException error = (LocalizedDomainException) thrown;
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED");
                    assertThat(error.details())
                            .containsEntry("status", 0)
                            .containsEntry("retryable", false);
                });
        assertThat(client.calls()).isEmpty();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void assertDecoded(String username, String password, String expected) {
        String header = headerFor(username, password);
        assertThat(header).startsWith("Basic ");
        assertThat(new String(Base64.getDecoder().decode(header.substring("Basic ".length())),
                StandardCharsets.UTF_8)).isEqualTo(expected);
        // 明文不泄漏的断言放在 credentialsDoNotLeakOutsideHeader 里用长随机凭据验证；
        // 短密码（如单个字符）可能恰好出现在 base64 字母表中，不能在此处做 doesNotContain。
    }

    private String headerFor(String username, String password) {
        return ReflectionTestUtils.invokeMethod(new NpmRegistryHttpClient(
                new RecordingHttpClient(objectMapper.createObjectNode()), REGISTRY_URL, username, password),
                "authorizationHeaderValue");
    }

    private String metadataDocument(String tarballUrl) {
        return "{\"name\":\"demo\",\"dist-tags\":{\"latest\":\"1.0.0\"},"
                + "\"versions\":{\"1.0.0\":{\"dist\":{\"tarball\":\"" + tarballUrl + "\"}}}}";
    }

    private static boolean hasHeader(Map<String, List<String>> headers, String name) {
        return headers.keySet().stream().anyMatch(key -> key.equalsIgnoreCase(name));
    }

    private static HttpServer startServer(HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        server.start();
        return server;
    }

    private static void respond(HttpExchange exchange, String body, String contentType) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** 从 exchange 的反查地址拼出实际监听端口，避免测试内硬编码端口。 */
    private static String portOf(HttpExchange exchange) {
        return String.valueOf(exchange.getHttpContext().getServer().getAddress().getPort());
    }

    private static String sha1Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(bytes);
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                out.append(String.format("%02x", value & 0xff));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 记录所有调用；任何带 header 的写方法都被视为越界并立即失败。 */
    private static final class RecordingHttpClient implements HttpClient {

        private final JsonNode payload;
        private final List<String> calls = new CopyOnWriteArrayList<>();

        private RecordingHttpClient(JsonNode payload) {
            this.payload = payload;
        }

        @Override
        public <T> T get(String uri, Class<T> responseType) {
            calls.add("GET " + uri);
            return responseType.cast(payload);
        }

        @Override
        public <T> T post(String uri, Object body, HttpHeaders headers, Class<T> responseType) {
            calls.add("POST " + uri);
            throw new AssertionError("npm read path must not POST; headers=" + headers);
        }

        @Override
        public <T> T postMultipart(String uri, MultiValueMap<String, Object> parts, Class<T> responseType) {
            calls.add("POST_MULTIPART " + uri);
            throw new AssertionError("npm read path must not POST multipart");
        }

        @Override
        public <T> T postMultipart(String uri, MultiValueMap<String, Object> parts, HttpHeaders headers,
                                   Class<T> responseType) {
            calls.add("POST_MULTIPART_WITH_HEADERS " + uri);
            throw new AssertionError("npm read path must not POST multipart with headers=" + headers);
        }

        @Override
        public boolean isHealthy(String healthUri) {
            calls.add("HEALTH " + healthUri);
            return true;
        }

        List<String> calls() {
            return List.copyOf(calls);
        }
    }
}
