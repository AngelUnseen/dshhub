package com.scb.dshhub.infra.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class WebClientHttpClientTest {

    private HttpServer server;
    private AtomicReference<String> requestBody;
    private AtomicReference<String> requestHeader;
    private AtomicReference<String> requestRawPath;

    @BeforeEach
    void setUp() throws IOException {
        requestBody = new AtomicReference<>();
        requestHeader = new AtomicReference<>();
        requestRawPath = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/json", this::handleJson);
        server.createContext("/", this::handleCatchAll);
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void postJson_sendsHeadersAndDecodesResponse() {
        WebClientHttpClient client = new WebClientHttpClient(WebClient.builder().build());

        @SuppressWarnings("unchecked")
        Map<String, Object> response = (Map<String, Object>) client.post(
                endpoint(),
                Map.of("message", "hello"),
                new org.springframework.http.HttpHeaders() {{ set("X-Test", "header-value"); }},
                Map.class
        );

        assertThat(response).containsEntry("ok", true);
        assertThat(requestHeader.get()).isEqualTo("header-value");
        assertThat(requestBody.get()).contains("\"message\":\"hello\"");
    }

    @Test
    void postJson_withoutHeaders_remainsSupported() {
        WebClientHttpClient client = new WebClientHttpClient(WebClient.builder().build());

        @SuppressWarnings("unchecked")
        Map<String, Object> response = (Map<String, Object>) client.post(endpoint(), Map.of("message", "legacy"), Map.class);

        assertThat(response).containsEntry("ok", true);
        assertThat(requestHeader.get()).isNull();
    }

    @Test
    void getKeepsAlreadyEncodedPackagePath() {
        WebClientHttpClient client = new WebClientHttpClient(WebClient.builder().build());
        // npm 私服把 scope 包名编成 `%40scope%2Fname`；再编一次会得到 `%2540...`，私服回 400。
        String encodedPath = "/%40astron-team%2Fskillhub-dsh";

        @SuppressWarnings("unchecked")
        Map<String, Object> response = (Map<String, Object>) client.get(
                "http://localhost:" + server.getAddress().getPort() + encodedPath, Map.class);

        assertThat(response).containsEntry("ok", true);
        assertThat(requestRawPath.get()).isEqualTo(encodedPath);
    }

    private String endpoint() {
        return "http://localhost:" + server.getAddress().getPort() + "/json";
    }

    private void handleCatchAll(HttpExchange exchange) throws IOException {
        requestRawPath.set(exchange.getRequestURI().getRawPath());
        byte[] response = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        try (var output = exchange.getResponseBody()) {
            output.write(response);
        }
    }

    private void handleJson(HttpExchange exchange) throws IOException {
        requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        requestHeader.set(exchange.getRequestHeaders().getFirst("X-Test"));
        byte[] response = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        try (var output = exchange.getResponseBody()) {
            output.write(response);
        }
    }
}
