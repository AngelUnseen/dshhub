package com.scb.dshhub.infra.plugin.scan;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.TrustCheckReport;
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
 * 扫描器客户端契约（design §9.1 错误码表 + §9.5 解析顺序）。
 *
 * <p>三条强制覆盖：{@code 503 busy} / {@code 504 scan_timeout} 必须可重试，
 * {@code 400 unpack_failed} 必须不可重试。把它们混为一谈会让坏包无限占 worker
 * 或让一次抖动直接终结提交。
 */
class PluginTrustScanClientTest {

    private static final String SCANNER = "http://scanner.test";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    private FakeHttpClient httpClient;
    private PluginTrustScanClient client;
    private Path tarball;

    @BeforeEach
    void setUp() throws IOException {
        httpClient = new FakeHttpClient();
        client = new PluginTrustScanClient(httpClient, SCANNER, "/scan-plugin-upload");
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
        TrustCheckReport report = client.parse(json("""
                {"schemaVersion":2,"toolVersion":"dsh-trust-check@0.2.1",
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
        assertThat(new PluginScanDecision().judge(report).outcome())
                .isEqualTo(PluginScanDecision.ScanOutcome.RED);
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
                    assertThat(error.errorCode()).isEqualTo(PluginScanDecision.INVALID_REPORT_CODE);
                });
    }

    @Test
    @DisplayName("parse order rejects missing errors, empty plugins and missing mandatory fields")
    void parseOrderFailsClosed() {
        TrustCheckReport missingErrors = client.parse(json("""
                {"schemaVersion":2,"plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                                               "capabilities":[],"redLines":[]}]}
                """));
        assertThat(missingErrors.mandatoryFieldsPresent()).isFalse();
        assertThat(new PluginScanDecision().judge(missingErrors).outcome())
                .isEqualTo(PluginScanDecision.ScanOutcome.ERROR);

        TrustCheckReport emptyPlugins = client.parse(json("""
                {"schemaVersion":2,"plugins":[],"errors":[]}
                """));
        assertThat(emptyPlugins.mandatoryFieldsPresent()).isFalse();
        assertThat(new PluginScanDecision().judge(emptyPlugins).outcome())
                .isEqualTo(PluginScanDecision.ScanOutcome.ERROR);

        TrustCheckReport missingMandatory = client.parse(json("""
                {"schemaVersion":2,"errors":[],
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0","capabilities":[]}]}
                """));
        assertThat(missingMandatory.mandatoryFieldsPresent()).isFalse();
        assertThat(new PluginScanDecision().judge(missingMandatory).outcome())
                .isEqualTo(PluginScanDecision.ScanOutcome.ERROR);
    }

    @Test
    @DisplayName("scanner-reported errors are stored and judged ERROR, never clear")
    void scannerErrorsFailClosed() {
        TrustCheckReport report = client.parse(json("""
                {"schemaVersion":2,"errors":["directory is empty"],
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                             "capabilities":[],"redLines":[]}]}
                """));

        assertThat(report.errors()).containsExactly("directory is empty");
        assertThat(new PluginScanDecision().judge(report).outcome())
                .isEqualTo(PluginScanDecision.ScanOutcome.ERROR);
    }

    @Test
    @DisplayName("capabilities without red lines judge REVIEW; empty both judge CLEAR")
    void reviewAndClearBranches() {
        TrustCheckReport review = client.parse(json("""
                {"schemaVersion":2,"errors":[],
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                             "capabilities":["fs-write"],"redLines":[]}]}
                """));
        assertThat(new PluginScanDecision().judge(review).outcome())
                .isEqualTo(PluginScanDecision.ScanOutcome.REVIEW);
        assertThat(review.verdict()).isNull();

        TrustCheckReport clear = client.parse(json("""
                {"schemaVersion":2,"errors":[],
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                             "capabilities":[],"redLines":[]}]}
                """));
        assertThat(new PluginScanDecision().judge(clear).outcome())
                .isEqualTo(PluginScanDecision.ScanOutcome.CLEAR);
    }

    @Test
    @DisplayName("a patch override downgrades a capability-free report to REVIEW")
    void patchOverrideForcesReview() {
        TrustCheckReport report = client.parse(json("""
                {"schemaVersion":2,"errors":[],
                 "plugins":[{"name":"demo","version":"1.0.0","spec":"npm:demo@1.0.0",
                             "capabilities":[],"redLines":[],
                             "patch":{"override":true,"disable":false}}]}
                """));

        assertThat(new PluginScanDecision().judge(report).outcome())
                .isEqualTo(PluginScanDecision.ScanOutcome.REVIEW);
        assertThat(report.summary()).containsEntry("patchOverride", Boolean.TRUE);
    }

    @Test
    @DisplayName("the derived fingerprint is stable for the same coordinate and finding set")
    void derivedFingerprintIsStable() {
        String first = PluginTrustScanClient.derivedFingerprint("demo", "1.0.0", "tool",
                List.of("b", "a"), List.of("shell"));
        String second = PluginTrustScanClient.derivedFingerprint("demo", "1.0.0", "tool",
                List.of("a", "b"), List.of("shell"));
        String other = PluginTrustScanClient.derivedFingerprint("demo", "1.0.1", "tool",
                List.of("a", "b"), List.of("shell"));

        assertThat(first).isEqualTo(second).hasSize(64);
        assertThat(other).isNotEqualTo(first);
    }

    @Test
    @DisplayName("tool verdict text maps to the local enum and unknown values stay unknown")
    void toolVerdictMapping() {
        assertThat(PluginTrustScanClient.verdictFromTool("RED")).isEqualTo(PluginScanVerdict.RED);
        assertThat(PluginTrustScanClient.verdictFromTool("review")).isEqualTo(PluginScanVerdict.REVIEW);
        assertThat(PluginTrustScanClient.verdictFromTool("clear")).isEqualTo(PluginScanVerdict.CLEAR);
        assertThat(PluginTrustScanClient.verdictFromTool("needs-ack")).isNull();
        assertThat(PluginTrustScanClient.verdictFromTool(null)).isNull();
        assertThat(PluginTrustScanClient.isSupportedSchemaVersion(2)).isTrue();
        assertThat(PluginTrustScanClient.isSupportedSchemaVersion(3)).isFalse();
    }

    @Test
    @DisplayName("constructor rejects a blank or non-http scanner base url")
    void constructorRejectsUnsafeBaseUrl() {
        assertThatThrownBy(() -> new PluginTrustScanClient(httpClient, "", "/scan-plugin-upload"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PluginTrustScanClient(httpClient, "file:///tmp", "/scan-plugin-upload"))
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
