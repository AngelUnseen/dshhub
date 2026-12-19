package com.scb.dshhub.infra.scanner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.security.SecurityScanRequest;
import com.scb.dshhub.domain.security.SecurityScanResponse;
import com.scb.dshhub.domain.security.SecurityVerdict;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 裁决投影：红线 → {@code BLOCKED}、能力/补丁覆盖 → {@code SUSPICIOUS}、其余 {@code SAFE}。
 *
 * <p>适配器直连 {@link PluginScannerService}（HTTP 传输层），所以这里替换的就是那个具体类——
 * 中间那层 {@code PluginTrustScanPort} 已经删除。
 */
class PluginScannerAdapterTest {

    private static final Path PACKAGE = Path.of("/tmp/dshhub-scans/42-1.zip");

    private final PluginScannerService scanner = mock(PluginScannerService.class);

    @Test
    void clearReportBecomesSafe() {
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(PluginScannerApiResponse.ok(null, List.of(), List.of(), Map.of(),
                        "fp-1", "dsh-trust-check@1.2.3", 2, 1_500L));

        SecurityScanResponse response = new PluginScannerAdapter(scanner).scan(request());

        assertThat(response.verdict()).isEqualTo(SecurityVerdict.SAFE);
        assertThat(response.findingsCount()).isZero();
        assertThat(response.scanId()).isEqualTo("scan-1");
        assertThat(response.fingerprint()).isEqualTo("fp-1");
        assertThat(response.scanDurationSeconds()).isEqualTo(1.5);
        verify(scanner).scan(eq(PACKAGE), eq("pkg"), eq("1.0.0"), eq("pkg@1.0.0"));
    }

    @Test
    void capabilitiesBecomeSuspicious() {
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(PluginScannerApiResponse.ok(null, List.of("net"), List.of(), Map.of(),
                        "fp-2", "tool", 2, 10L));

        SecurityScanResponse response = new PluginScannerAdapter(scanner).scan(request());

        assertThat(response.verdict()).isEqualTo(SecurityVerdict.SUSPICIOUS);
        assertThat(response.findingsCount()).isEqualTo(1);
        assertThat(response.maxSeverity()).isEqualTo("MEDIUM");
        assertThat(response.findings()).singleElement()
                .satisfies(finding -> assertThat(finding.category()).isEqualTo("capability"));
    }

    @Test
    void redLinesBecomeBlockedAndOutrankCapabilities() {
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(PluginScannerApiResponse.ok(null, List.of("net"), List.of("EXEC"),
                        Map.of(), "fp-3", "tool", 2, 10L));

        SecurityScanResponse response = new PluginScannerAdapter(scanner).scan(request());

        assertThat(response.verdict()).isEqualTo(SecurityVerdict.BLOCKED);
        assertThat(response.findingsCount()).isEqualTo(2);
        assertThat(response.maxSeverity()).isEqualTo("HIGH");
    }

    @Test
    void patchOverrideWithoutCapabilitiesIsSuspicious() {
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(PluginScannerApiResponse.ok(null, List.of(), List.of(),
                        Map.of("patchOverride", Boolean.TRUE), "fp-4", "tool", 2, 0L));

        SecurityScanResponse response = new PluginScannerAdapter(scanner).scan(request());

        assertThat(response.verdict()).isEqualTo(SecurityVerdict.SUSPICIOUS);
        assertThat(response.findingsCount()).isZero();
        assertThat(response.scanDurationSeconds()).isZero();
    }

    @Test
    void capabilityEvidenceFillsLocationAndSnippetLikeSkillFindings() {
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(PluginScannerApiResponse.ok(null, List.of("network"), List.of(),
                        Map.of(), "fp-5", "dsh-trust-check@0.2.1", 2, 10L,
                        List.of(new PluginScannerApiResponse.PluginEvidence(
                                "network", "lib/fetch.js", 12, "fetch(url)", "network.fetch"))));

        SecurityScanResponse response = new PluginScannerAdapter(scanner).scan(request());

        assertThat(response.verdict()).isEqualTo(SecurityVerdict.SUSPICIOUS);
        assertThat(response.findings()).singleElement().satisfies(finding -> {
            assertThat(finding.ruleId()).isEqualTo("network");
            assertThat(finding.title()).isEqualTo("network");
            assertThat(finding.category()).isEqualTo("capability");
            assertThat(finding.severity()).isEqualTo("MEDIUM");
            assertThat(finding.filePath()).isEqualTo("lib/fetch.js");
            assertThat(finding.lineNumber()).isEqualTo(12);
            assertThat(finding.codeSnippet()).isEqualTo("fetch(url)");
            assertThat(finding.remediation()).isNull();
            assertThat(finding.analyzer()).isEqualTo("plugin-scanner");
        });
    }

    @Test
    void reportScanIdIsRecordedSeparatelyFromTaskId() {
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(PluginScannerApiResponse.ok(null, List.of("network"), List.of(),
                        Map.of(), "fp-7", "tool", 2, 10L, List.of(), "plugin-scan-abc"));

        SecurityScanResponse response = new PluginScannerAdapter(scanner).scan(request());

        assertThat(response.scanId()).isEqualTo("plugin-scan-abc");
    }

    @Test
    void eachEvidenceRowBecomesItsOwnCapabilityFinding() {
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(PluginScannerApiResponse.ok(null, List.of("fs-write"), List.of(),
                        Map.of(), "fp-6", "tool", 2, 10L,
                        List.of(new PluginScannerApiResponse.PluginEvidence(
                                        "fs-write", "lib/a.js", 3, "writeFile(p, data)", null),
                                new PluginScannerApiResponse.PluginEvidence(
                                        "fs-write", "lib/b.js", 8, "appendFile(p, data)", null),
                                new PluginScannerApiResponse.PluginEvidence(
                                        "network", "lib/c.js", 1, "fetch(url)", null))));

        SecurityScanResponse response = new PluginScannerAdapter(scanner).scan(request());

        assertThat(response.findingsCount()).isEqualTo(2);
        assertThat(response.findings()).extracting(finding -> finding.filePath())
                .containsExactly("lib/a.js", "lib/b.js");
    }

    @Test
    void incompleteReportFailsTheAttemptAsRetryable() {
        // 结构化问题（报告本身读不出来）仍是扫描器侧故障：保持可重试，等恢复窗口。
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(PluginScannerApiResponse.incomplete(2, "tool", List.of("missing fields")));

        assertThatThrownBy(() -> new PluginScannerAdapter(scanner).scan(request()))
                .isInstanceOf(SecurityScanException.class)
                .satisfies(error -> assertThat(((SecurityScanException) error).isScannerUnavailable()).isTrue());
    }

    @Test
    void packageErrorsFailTheAttemptWithTheRealReason() {
        // 真实事故：包里没有构建产物（lib/index.js），扫描器给出包级错误。
        // 同一份冻结字节重扫结论不会变，所以这是终态失败，且原因要原样保留。
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(PluginScannerApiResponse.incomplete(2, "dsh-trust-check@1.2.3",
                        List.of("primary entry unreadable or missing: ./lib/index.js"), true));

        assertThatThrownBy(() -> new PluginScannerAdapter(scanner).scan(request()))
                .isInstanceOf(SecurityScanException.class)
                .satisfies(error -> {
                    SecurityScanException scanError = (SecurityScanException) error;
                    assertThat(scanError.isRetryable()).isFalse();
                    assertThat(scanError.isScannerUnavailable()).isFalse();
                    assertThat(scanError.getMessage())
                            .startsWith("Plugin scan failed:")
                            .contains("primary entry unreadable or missing: ./lib/index.js")
                            .contains("resubmit");
                });
    }

    @Test
    void packageErrorReasonsNeverLeakContainerPaths() {
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(PluginScannerApiResponse.incomplete(2, "tool", List.of(
                        "cannot read /tmp/dshhub-plugin-scans/plugin-scan-3uz5bhte/package/package.json: EACCES"),
                        true));

        assertThatThrownBy(() -> new PluginScannerAdapter(scanner).scan(request()))
                .satisfies(error -> assertThat(error.getMessage())
                        .contains("<package>")
                        .doesNotContain("/tmp/")
                        .doesNotContain("plugin-scan-3uz5bhte"));
    }

    @Test
    void retryableDomainFailureStaysRetryable() {
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenThrow(new DomainUnavailableException("plugin.error.scanFailed",
                        "PLUGIN_SCAN_FAILED", Map.of("retryable", true)));

        assertThatThrownBy(() -> new PluginScannerAdapter(scanner).scan(request()))
                .isInstanceOf(SecurityScanException.class)
                .satisfies(error -> assertThat(((SecurityScanException) error).isScannerUnavailable()).isTrue());
    }

    @Test
    void permanentDomainFailureDoesNotLookLikeAnOutage() {
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenThrow(new DomainBadRequestException("plugin.error.scanPackageInvalid",
                        "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID", Map.of("retryable", false)));

        assertThatThrownBy(() -> new PluginScannerAdapter(scanner).scan(request()))
                .isInstanceOf(SecurityScanException.class)
                .satisfies(error -> {
                    SecurityScanException scanError = (SecurityScanException) error;
                    assertThat(scanError.isScannerUnavailable()).isFalse();
                    assertThat(scanError.isRetryable()).isFalse();
                });
    }

    @Test
    void permanentDomainFailureKeepsTheTransportReason() {
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenThrow(new DomainBadRequestException("plugin.error.scanPackageInvalid",
                        "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID",
                        Map.of("retryable", false, "reason", "plugin scanner could not unpack the package")));

        assertThatThrownBy(() -> new PluginScannerAdapter(scanner).scan(request()))
                .satisfies(error -> assertThat(error.getMessage())
                        .contains("plugin scanner could not unpack the package"));
    }

    private static SecurityScanRequest request() {
        return new SecurityScanRequest("scan-1", 42L, PACKAGE.toString(), Map.of(
                PluginScannerAdapter.OPTION_PACKAGE_NAME, "pkg",
                PluginScannerAdapter.OPTION_VERSION, "1.0.0",
                PluginScannerAdapter.OPTION_SPEC, "pkg@1.0.0"));
    }
}
