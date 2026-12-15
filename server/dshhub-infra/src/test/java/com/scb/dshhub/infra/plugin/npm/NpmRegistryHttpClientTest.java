package com.scb.dshhub.infra.plugin.npm;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.infra.http.HttpClient;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.MultiValueMap;

/**
 * npm registry 适配器契约：读取侧强制匿名（PRD v2.22 §6.2 / design §11.4），写入侧账密单独组装
 * Basic Auth 头（design §3.3）。
 *
 * <p>核心回归点是 tarball 下载：它走适配器内部的 JDK HttpClient，而不是注入的 {@link HttpClient}，
 * 因此用进程内 HTTP Server 捕获真实请求头，才能证明 Bearer 头确实已被移除。
 */
class NpmRegistryHttpClientTest {

    private static final String REGISTRY_URL = "http://registry.test";
    private static final byte[] TARBALL_BYTES = {1, 2, 3, 4, 5};

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    private HttpServer tarballServer;
    private List<Boolean> authorizationHeaderPresent;

    @BeforeEach
    void setUp() throws IOException {
        authorizationHeaderPresent = new CopyOnWriteArrayList<>();
        tarballServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        tarballServer.createContext("/", exchange -> {
            authorizationHeaderPresent.add(exchange.getRequestHeaders().containsKey("Authorization"));
            exchange.sendResponseHeaders(200, TARBALL_BYTES.length);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(TARBALL_BYTES);
            }
        });
        tarballServer.start();
    }

    @AfterEach
    void tearDown() {
        if (tarballServer != null) {
            tarballServer.stop(0);
        }
    }

    @Test
    @DisplayName("tarball download is anonymous even when write credentials are configured")
    void downloadTarballSendsNoAuthorizationHeader() throws IOException {
        String tarballUrl = "http://127.0.0.1:" + tarballServer.getAddress().getPort() + "/demo-1.0.0.tgz";
        NpmRegistryHttpClient adapter = new NpmRegistryHttpClient(
                new FakeHttpClient(metadataWithTarball(tarballUrl)),
                REGISTRY_URL, "svc-user", "svc-password");

        Path target = tempDir.resolve("demo-1.0.0.tgz");
        ReflectionTestUtils.invokeMethod(adapter, "downloadTarball", "demo", "1.0.0", target);

        assertThat(Files.readAllBytes(target)).isEqualTo(TARBALL_BYTES);
        assertThat(authorizationHeaderPresent).isNotEmpty().containsOnly(false);
    }

    @Test
    @DisplayName("write credentials produce a Basic Auth header that decodes back to username:password")
    void authorizationHeaderValueUsesBasicAuth() {
        NpmRegistryHttpClient adapter = new NpmRegistryHttpClient(
                new FakeHttpClient(objectMapper.createObjectNode()),
                REGISTRY_URL, "svc-user", "p@ss:word");

        String header = ReflectionTestUtils.invokeMethod(adapter, "authorizationHeaderValue");

        assertThat(header).startsWith("Basic ");
        String decoded = new String(
                Base64.getDecoder().decode(header.substring("Basic ".length())), StandardCharsets.UTF_8);
        assertThat(decoded).isEqualTo("svc-user:p@ss:word");
    }

    @Test
    @DisplayName("missing either credential means no write credentials and yields an empty header")
    void authorizationHeaderValueIsEmptyWhenCredentialsIncomplete() {
        assertThat(headerFor(null, "pw")).isEmpty();
        assertThat(headerFor("user", null)).isEmpty();
        assertThat(headerFor("", "pw")).isEmpty();
        assertThat(headerFor("user", "")).isEmpty();
        assertThat(headerFor("   ", "pw")).isEmpty();
        assertThat(headerFor("user", "  ")).isEmpty();
        assertThat(headerFor(null, null)).isEmpty();
    }

    @Test
    @DisplayName("publish refuses a staged artifact that is missing before touching the network")
    void publishRejectsMissingArtifact() {
        NpmRegistryHttpClient adapter = new NpmRegistryHttpClient(
                new FakeHttpClient(objectMapper.createObjectNode()),
                REGISTRY_URL, "svc-user", "svc-password");

        assertThatThrownBy(() -> adapter.publish(tempDir.resolve("package.tgz"), "demo", "1.0.0"))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.errorCode())
                                .isEqualTo("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED"));
    }

    private String headerFor(String username, String password) {
        return ReflectionTestUtils.invokeMethod(new NpmRegistryHttpClient(
                new FakeHttpClient(objectMapper.createObjectNode()), REGISTRY_URL, username, password),
                "authorizationHeaderValue");
    }

    private JsonNode metadataWithTarball(String tarballUrl) throws IOException {
        String json = "{\"name\":\"demo\",\"versions\":{\"1.0.0\":{\"dist\":{\"tarball\":\""
                + tarballUrl + "\"}}}}";
        return objectMapper.readTree(json);
    }

    /** 只服务于元数据 GET；tarball 下载由适配器内部 JDK HttpClient 完成并由进程内 Server 捕获。 */
    private static final class FakeHttpClient implements HttpClient {

        private final JsonNode metadata;

        private FakeHttpClient(JsonNode metadata) {
            this.metadata = metadata;
        }

        @Override
        public <T> T get(String uri, Class<T> responseType) {
            return responseType.cast(metadata);
        }

        @Override
        public <T> T post(String uri, Object body, HttpHeaders headers, Class<T> responseType) {
            throw new UnsupportedOperationException("npm registry reads never POST");
        }

        @Override
        public <T> T postMultipart(String uri, MultiValueMap<String, Object> parts, Class<T> responseType) {
            throw new UnsupportedOperationException("npm registry reads never POST multipart");
        }

        @Override
        public <T> T postMultipart(String uri, MultiValueMap<String, Object> parts, HttpHeaders headers,
                                   Class<T> responseType) {
            throw new UnsupportedOperationException("npm registry reads never POST multipart");
        }

        @Override
        public boolean isHealthy(String healthUri) {
            return true;
        }
    }
}
