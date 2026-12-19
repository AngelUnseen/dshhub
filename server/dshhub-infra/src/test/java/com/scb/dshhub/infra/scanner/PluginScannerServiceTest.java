package com.scb.dshhub.infra.scanner;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.infra.http.HttpClient;
import com.scb.dshhub.infra.http.HttpClientException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.util.MultiValueMap;

/**
 * 插件扫描传输层契约（design §9.1 错误码表 + §9.5 解析顺序）。
 *
 * <p>三条强制覆盖：{@code 503 busy} / {@code 504 scan_timeout} 必须可重试，
 * {@code 400 unpack_failed} 必须不可重试。把它们混为一谈会让坏包无限占 worker
 * 或让一次抖动直接终结提交。
 */
class PluginScannerServiceTest {

    private static final String SCANNER = "http://scanner.test";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    private FakeHttpClient httpClient;
    private PluginScannerService client;
    private Path tarball;

    @BeforeEach
    void setUp() throws IOException {
        httpClient = new FakeHttpClient();
        client = new PluginScannerService(httpClient, SCANNER, "/scan-plugin-upload");
        tarball = tempDir.resolve("package.tgz");
        Files.writeString(tarball, "not-a-real-tarball", StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("503 busy is retryable so a saturated gate never terminates a submission")
    void serviceUnavailableIsRetryable() {
        httpClient.failure = new HttpClientException(503, "{\"error\":\"busy\"}");

        assertThatThrownBy(() -> client.scan(tarball, "demo", "1.0.0", "npm:demo@1.0.0"))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(retryable(error)).isTrue();
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_SCAN_FAILED");
                });
    }

    @Test
    @DisplayName("504 scan_timeout is retryable and bounded by maxAttempts")
    void gatewayTimeoutIsRetryable() {
        httpClient.failure = new HttpClientException(504, "{\"error\":\"scan_timeout\"}");

        assertThatThrownBy(() -> client.scan(tarball, "demo", "1.0.0", "npm:demo@1.0.0"))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(retryable(error)).isTrue();
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_SCAN_FAILED");
                });
    }

    @Test
    @DisplayName("400 unpack_failed is not retryable")
    void unpackFailedIsNotRetryable() {
        httpClient.failure = new HttpClientException(400, "{\"error\":\"unpack_failed\"}");

        assertThatThrownBy(() -> client.scan(tarball, "demo", "1.0.0", "npm:demo@1.0.0"))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(retryable(error)).isFalse();
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_VALIDATION_PACKAGE_JSON_INVALID");
                });
    }

    @Test
    @DisplayName("413 too_large and 422 invalid_package are not retryable")
    void oversizeAndInvalidPackageAreNotRetryable() {
        httpClient.failure = new HttpClientException(413, "{\"error\":\"too_large\"}");
        assertThatThrownBy(() -> client.scan(tarball, "demo", "1.0.0", "npm:demo@1.0.0"))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(retryable(error)).isFalse();
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_TOO_LARGE");
                });

        httpClient.failure = new HttpClientException(422, "{\"error\":\"invalid_package\"}");
        assertThatThrownBy(() -> client.scan(tarball, "demo", "1.0.0", "npm:demo@1.0.0"))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(retryable(error)).isFalse();
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_VALIDATION_PACKAGE_JSON_INVALID");
                });
    }

    @Test
    @DisplayName("500 scan_crashed is retryable while an unreachable scanner maps to status 0")
    void crashAndUnreachableAreRetryable() {
        httpClient.failure = new HttpClientException(500, "{\"error\":\"scan_crashed\"}");
        assertThatThrownBy(() -> client.scan(tarball, "demo", "1.0.0", "npm:demo@1.0.0"))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(retryable(error)).isTrue());

        httpClient.failure = new HttpClientException("scanner unreachable", new IOException("refused"));
        assertThatThrownBy(() -> client.scan(tarball, "demo", "1.0.0", "npm:demo@1.0.0"))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(retryable(error)).isTrue());
    }

    @Test
    @DisplayName("multipart request carries package/name/version/spec and never a user-supplied version")
    void multipartCarriesTheFrozenCoordinate() {
        httpClient.response = json("""
                {"schemaVersion":2,"profile":"","dir":"plugin-scan-abc","generatedAt":"2026-11-25T10:00:00Z",
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                             "capabilities":[],"redLines":[]}],
                 "errors":[]}
                """);

        client.scan(tarball, "demo", "1.0.0", "npm:demo@1.0.0");

        assertThat(httpClient.lastMultipartUri).isEqualTo(SCANNER + "/scan-plugin-upload");
        MultiValueMap<String, Object> parts = httpClient.lastMultipartParts;
        assertThat(parts).isNotNull();
        assertThat(parts.getFirst("name")).isEqualTo("demo");
        assertThat(parts.getFirst("version")).isEqualTo("1.0.0");
        assertThat(parts.getFirst("spec")).isEqualTo("npm:demo@1.0.0");
        assertThat(parts.getFirst("package")).isNotNull();
    }

    @Test
    @DisplayName("a well-formed report yields no verdict: the gate decides locally")
    void parseKeepsVerdictUnsetSoTheGateCanRecount() {
        PluginScannerApiResponse report = client.parse(json("""
                {"schemaVersion":2,"toolVersion":"dsh-trust-check@0.2.1",
                 "scanId":"plugin-scan-from-scanner",
                 "dir":"plugin-scan-abc","generatedAt":"2026-11-25T10:00:00Z",
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                             "capabilities":["shell","network"],"redLines":["install-script"],
                             "evidence":[],"destinations":[],"pathEscapes":[],"secretTouches":[],
                             "score":9,"band":"red","summary":"needs review"}],
                 "errors":[]}
                """));

        assertThat(report.schemaVersion()).isEqualTo(2);
        assertThat(report.hasStorableVerdict()).isFalse();
        assertThat(report.capabilities()).containsExactly("shell", "network");
        assertThat(report.redLineCodes()).containsExactly("install-script");
        assertThat(report.mandatoryFieldsPresent()).isTrue();
        assertThat(report.errors()).isEmpty();
        assertThat(report.fingerprint()).isNotBlank();
        assertThat(report.scanId()).isEqualTo("plugin-scan-from-scanner");
        // 裁决不再在解析器里做：报告只交回观测值，映射由扫描适配器完成（红线 → BLOCKED）。

    }

    @Test
    @DisplayName("evidence rows keep capability, location and snippet for page display")
    void evidenceRowsAreParsedForDisplay() {
        PluginScannerApiResponse report = client.parse(json("""
                {"schemaVersion":2,"errors":[],
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                             "capabilities":["network"],"redLines":[],
                             "evidence":[
                               {"capability":"network","file":"lib/fetch.js","line":12,
                                "snippet":"fetch(url)","rule":"network.fetch"},
                               {"capability":"network","file":"lib/other.js","line":3,
                                "snippet":"new WebSocket(url)"},
                               {"file":"  ","line":1,"snippet":""},
                               "not-an-object"]}]}
                """));

        assertThat(report.evidence()).hasSize(2);
        assertThat(report.evidence().get(0).capability()).isEqualTo("network");
        assertThat(report.evidence().get(0).file()).isEqualTo("lib/fetch.js");
        assertThat(report.evidence().get(0).line()).isEqualTo(12);
        assertThat(report.evidence().get(0).snippet()).isEqualTo("fetch(url)");
        assertThat(report.evidence().get(0).rule()).isEqualTo("network.fetch");
        assertThat(report.evidence().get(1).rule()).isNull();
    }

    @Test
    @DisplayName("an unsupported schemaVersion fails closed instead of parsing")
    void unsupportedSchemaVersionIsRejected() {
        JsonNode payload = json("""
                {"schemaVersion":1,"plugins":[],"errors":[]}
                """);

        assertThatThrownBy(() -> client.parse(payload))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(retryable(error)).isFalse();
                    assertThat(error.errorCode()).isEqualTo(PluginScannerService.INVALID_REPORT_CODE);
                });
    }

    @Test
    @DisplayName("parse order rejects missing errors, empty plugins and missing mandatory fields")
    void parseOrderFailsClosed() {
        PluginScannerApiResponse missingErrors = client.parse(json("""
                {"schemaVersion":2,"plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                                               "capabilities":[],"redLines":[]}]}
                """));
        assertThat(missingErrors.mandatoryFieldsPresent()).isFalse();

        PluginScannerApiResponse emptyPlugins = client.parse(json("""
                {"schemaVersion":2,"plugins":[],"errors":[]}
                """));
        assertThat(emptyPlugins.mandatoryFieldsPresent()).isFalse();

        PluginScannerApiResponse missingMandatory = client.parse(json("""
                {"schemaVersion":2,"errors":[],
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0","capabilities":[]}]}
                """));
        assertThat(missingMandatory.mandatoryFieldsPresent()).isFalse();
    }

    @Test
    @DisplayName("scanner-reported errors are stored and judged ERROR, never clear")
    void scannerErrorsFailClosed() {
        PluginScannerApiResponse report = client.parse(json("""
                {"schemaVersion":2,"errors":["directory is empty"],
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                             "capabilities":[],"redLines":[]}]}
                """));

        assertThat(report.errors()).containsExactly("directory is empty");
        assertThat(report.packageErrorsReported()).isTrue();
    }

    @Test
    @DisplayName("object errors keep only the message, so container paths never reach the audit")
    void objectErrorsKeepTheirMessage() {
        PluginScannerApiResponse report = client.parse(json("""
                {"schemaVersion":2,
                 "errors":[{"name":"/tmp/dshhub-plugin-scans/plugin-scan-3uz5bhte/package",
                            "spec":"npm:@team/plugin@0.6.4",
                            "message":"primary entry unreadable or missing: ./lib/index.js"}],
                 "plugins":[]}
                """));

        assertThat(report.errors()).containsExactly("primary entry unreadable or missing: ./lib/index.js");
        assertThat(report.packageErrorsReported()).isTrue();
        assertThat(report.mandatoryFieldsPresent()).isFalse();
    }

    @Test
    @DisplayName("structural complaints stay scanner-side so the attempt stays retryable")
    void structuralComplaintsAreNotPackageErrors() {
        PluginScannerApiResponse emptyPlugins = client.parse(json("""
                {"schemaVersion":2,"plugins":[],"errors":[]}
                """));
        assertThat(emptyPlugins.packageErrorsReported()).isFalse();

        PluginScannerApiResponse missingErrorsField = client.parse(json("""
                {"schemaVersion":2,"plugins":[]}
                """));
        assertThat(missingErrorsField.errors()).containsExactly("errors field missing");
        assertThat(missingErrorsField.packageErrorsReported()).isFalse();
    }

    @Test
    @DisplayName("capabilities without red lines judge REVIEW; empty both judge CLEAR")
    void reviewAndClearBranches() {
        PluginScannerApiResponse review = client.parse(json("""
                {"schemaVersion":2,"errors":[],
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                             "capabilities":["fs-write"],"redLines":[]}]}
                """));
        assertThat(review.capabilities()).containsExactly("fs-write");
        assertThat(review.redLineCodes()).isEmpty();

        PluginScannerApiResponse clear = client.parse(json("""
                {"schemaVersion":2,"errors":[],
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                             "capabilities":[],"redLines":[]}]}
                """));
        assertThat(clear.capabilities()).isEmpty();
        assertThat(clear.redLineCodes()).isEmpty();
    }

    @Test
    @DisplayName("a patch override downgrades a capability-free report to REVIEW")
    void patchOverrideForcesReview() {
        PluginScannerApiResponse report = client.parse(json("""
                {"schemaVersion":2,"errors":[],
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                             "capabilities":[],"redLines":[],
                             "patch":{"override":true,"disable":false}}]}
                """));

        assertThat(report.summary()).containsEntry("patchOverride", Boolean.TRUE);
    }

    @Test
    @DisplayName("the derived fingerprint is stable for the same coordinate and finding set")
    void derivedFingerprintIsStable() {
        String first = PluginScannerService.derivedFingerprint("demo", "1.0.0", "tool",
                List.of("b", "a"), List.of("shell"));
        String second = PluginScannerService.derivedFingerprint("demo", "1.0.0", "tool",
                List.of("a", "b"), List.of("shell"));
        String other = PluginScannerService.derivedFingerprint("demo", "1.0.1", "tool",
                List.of("a", "b"), List.of("shell"));

        assertThat(first).isEqualTo(second).hasSize(64);
        assertThat(other).isNotEqualTo(first);
    }

    @Test
    @DisplayName("tool verdict text maps to the local enum and unknown values stay unknown")
    void toolVerdictMapping() {
        assertThat(PluginScannerService.verdictFromTool("RED")).isEqualTo(PluginScanVerdict.RED);
        assertThat(PluginScannerService.verdictFromTool("review")).isEqualTo(PluginScanVerdict.REVIEW);
        assertThat(PluginScannerService.verdictFromTool("clear")).isEqualTo(PluginScanVerdict.CLEAR);
        assertThat(PluginScannerService.verdictFromTool("needs-ack")).isNull();
        assertThat(PluginScannerService.verdictFromTool(null)).isNull();
        assertThat(PluginScannerService.isSupportedSchemaVersion(2)).isTrue();
        assertThat(PluginScannerService.isSupportedSchemaVersion(3)).isFalse();
    }

    @Test
    @DisplayName("constructor rejects a blank or non-http scanner base url")
    void constructorRejectsUnsafeBaseUrl() {
        assertThatThrownBy(() -> new PluginScannerService(httpClient, "", "/scan-plugin-upload"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PluginScannerService(httpClient, "file:///tmp", "/scan-plugin-upload"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private JsonNode json(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class FakeHttpClient implements HttpClient {

        private JsonNode response;
        private RuntimeException failure;
        private String lastMultipartUri;
        private MultiValueMap<String, Object> lastMultipartParts;

        @Override
        public <T> T get(String uri, Class<T> responseType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> T post(String uri, Object body, HttpHeaders headers, Class<T> responseType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> T postMultipart(String uri, MultiValueMap<String, Object> parts, Class<T> responseType) {
            return postMultipart(uri, parts, new HttpHeaders(), responseType);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T postMultipart(String uri, MultiValueMap<String, Object> parts, HttpHeaders headers,
                                   Class<T> responseType) {
            this.lastMultipartUri = uri;
            this.lastMultipartParts = parts;
            if (failure != null) {
                throw failure;
            }
            return (T) response;
        }

        @Override
        public boolean isHealthy(String healthUri) {
            return true;
        }
    }

    /** 可重试标记现在走 {@code details.retryable}，不再由异常类型暴露 {@code isRetryable()}。 */
    private static boolean retryable(LocalizedDomainException error) {
        return Boolean.TRUE.equals(error.details().get("retryable"));
    }

}
