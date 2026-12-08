package com.scb.dshhub.task.plugin;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;

import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginTrustScanPort;
import com.scb.dshhub.domain.plugin.scan.TrustCheckReport;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.service.plugin.PluginPackageMaterializer;
import com.scb.dshhub.service.plugin.PluginVersionStateService;
import com.scb.dshhub.service.plugin.StagedPackage;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 扫描轮次的执行链（design §4.2 / §5.3）。
 *
 * <p>worker 只负责"读暂存包 → 调扫描器 → 交回一个短事务"，因此这里钉住三件事：
 * 裁决与报告原样交给版本；扫描器失败被分成可重试/不可重试两档；过期回调被拒绝但不再炸穿调度。
 */
class PluginVersionScanWorkerTest {

    private static final long PLUGIN_ID = 31L;
    private static final long VERSION_ID = 41L;
    private static final int MAX_ATTEMPTS = 5;

    @TempDir
    Path workRoot;

    private PluginVersionStateService state;
    private PluginPackageMaterializer materializer;
    private PluginTrustScanPort scanner;
    private PluginVersionScanWorker worker;

    @BeforeEach
    void setUp() {
        state = mock(PluginVersionStateService.class);
        materializer = mock(PluginPackageMaterializer.class);
        scanner = mock(PluginTrustScanPort.class);
        Plugin plugin = mock(Plugin.class);
        when(plugin.getPackageName()).thenReturn("demo");
        when(state.loadPublicationPlugin(PLUGIN_ID)).thenReturn(plugin);
        worker = new PluginVersionScanWorker(state, materializer, scanner, new PluginScanDecision(),
                new PluginSubmitRetryPolicy(MAX_ATTEMPTS), 2);
    }

    @Test
    void clearResultCommitsByVersionId() {
        PluginVersion version = claimedVersion(PluginSubmitSource.NPM);
        StagedPackage staged = staged(version, PluginSubmitSource.NPM);
        when(materializer.materializeForScan(version, "demo")).thenReturn(staged);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);
        when(scanner.scan(any(), eq("demo"), eq("1.0.0"), anyString())).thenReturn(report);

        worker.process(version);

        ArgumentCaptor<PluginScanDecision.ScanJudgement> judgement =
                ArgumentCaptor.forClass(PluginScanDecision.ScanJudgement.class);
        verify(state).completeVersionScan(eq(VERSION_ID), eq(1), eq(staged), eq(report), judgement.capture());
        assertThat(judgement.getValue().outcome()).isEqualTo(PluginScanDecision.ScanOutcome.CLEAR);
        verify(materializer).cleanup(staged.tarballPath().getParent());
    }

    @Test
    @DisplayName("REVIEW still completes the scan: capabilities are disclosed, not blocking")
    void reviewStillCompletes() {
        PluginVersion version = claimedVersion(PluginSubmitSource.NPM);
        StagedPackage staged = staged(version, PluginSubmitSource.NPM);
        when(materializer.materializeForScan(version, "demo")).thenReturn(staged);
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(TrustCheckReport.ok(null, List.of("fs-write"), List.of(), Map.of(),
                        "fingerprint", "tool", 2, 5L));

        worker.process(version);

        ArgumentCaptor<PluginScanDecision.ScanJudgement> judgement =
                ArgumentCaptor.forClass(PluginScanDecision.ScanJudgement.class);
        verify(state).completeVersionScan(eq(VERSION_ID), eq(1), eq(staged), any(), judgement.capture());
        assertThat(judgement.getValue().outcome()).isEqualTo(PluginScanDecision.ScanOutcome.REVIEW);
    }

    @Test
    @DisplayName("a git source scans the frozen commit, not the default branch")
    void gitSourceScansTheFrozenCommit() {
        PluginVersion version = claimedVersion(PluginSubmitSource.GIT);
        version.setGitUrl("https://git.example/demo.git");
        version.setGitCommit("a".repeat(40));
        StagedPackage staged = new StagedPackage(VERSION_ID, "demo", "1.0.0", PluginSourceType.GIT,
                PluginSubmitSource.GIT,
                workRoot.resolve("version-41").resolve("package.tgz"),
                "plugin/staging/41/package.tgz", 7L, "sha512", null, null, "{}",
                null, null, null,
                "https://git.example/demo.git", "a".repeat(40), Instant.now());
        when(materializer.materializeForScan(version, "demo")).thenReturn(staged);
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                        "fingerprint", "tool", 2, 5L));

        worker.process(version);

        ArgumentCaptor<String> spec = ArgumentCaptor.forClass(String.class);
        verify(scanner).scan(any(), eq("demo"), eq("1.0.0"), spec.capture());
        assertThat(spec.getValue()).contains("a".repeat(40));
    }

    @Test
    @DisplayName("an unreadable staged package fails the attempt without a retry")
    void unreadableStagedPackageIsTerminal() {
        PluginVersion version = claimedVersion(PluginSubmitSource.NPM);
        when(materializer.materializeForScan(version, "demo"))
                .thenThrow(new DomainConflictException("plugin.error.stagedPackageMismatch", "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH", Map.of()));

        worker.process(version);

        verify(state).failVersionScan(eq(VERSION_ID), eq(1), eq("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH"),
                eq("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH"), isNull());
    }

    @Test
    @DisplayName("an unexpected local failure schedules a backoff retry")
    void unexpectedMaterialisationFailureRetries() {
        PluginVersion version = claimedVersion(PluginSubmitSource.NPM);
        when(materializer.materializeForScan(version, "demo"))
                .thenThrow(new IllegalStateException("disk hiccup"));

        worker.process(version);

        ArgumentCaptor<Instant> retryAt = ArgumentCaptor.forClass(Instant.class);
        verify(state).failVersionScan(eq(VERSION_ID), eq(1), eq("PLUGIN_SCAN_FAILED"),
                eq("PLUGIN_SCAN_FAILED"), retryAt.capture());
        assertThat(retryAt.getValue()).isAfter(Instant.now().minusSeconds(1));
    }

    @Test
    @DisplayName("a retryable scanner rejection schedules a retry")
    void retryableScannerRejectionRetries() {
        PluginVersion version = claimedVersion(PluginSubmitSource.NPM);
        StagedPackage staged = staged(version, PluginSubmitSource.NPM);
        when(materializer.materializeForScan(version, "demo")).thenReturn(staged);
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenThrow(new DomainUnavailableException("plugin.error.scanFailed", "PLUGIN_SCAN_TIMEOUT",
                        Map.of("retryable", true, "reason", "scanner timeout")));

        worker.process(version);

        verify(state).failVersionScan(eq(VERSION_ID), eq(1), eq("PLUGIN_SCAN_TIMEOUT"),
                eq("PLUGIN_SCAN_TIMEOUT"), any(Instant.class));
        verify(materializer).cleanup(staged.tarballPath().getParent());
    }

    @Test
    @DisplayName("a non-retryable scanner rejection terminates on the first attempt")
    void nonRetryableScannerRejectionIsTerminal() {
        PluginVersion version = claimedVersion(PluginSubmitSource.NPM);
        StagedPackage staged = staged(version, PluginSubmitSource.NPM);
        when(materializer.materializeForScan(version, "demo")).thenReturn(staged);
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenThrow(new DomainBadRequestException("plugin.error.scanPackageInvalid",
                        "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID",
                        Map.of("retryable", false, "reason", "package.json does not match")));

        worker.process(version);

        verify(state).failVersionScan(eq(VERSION_ID), eq(1),
                eq("PLUGIN_VALIDATION_PACKAGE_JSON_INVALID"),
                eq("PLUGIN_VALIDATION_PACKAGE_JSON_INVALID"), isNull());
    }

    @Test
    @DisplayName("an ERROR verdict is reported as a retryable scan failure, never as a stored verdict")
    void errorJudgementFailsTheAttempt() {
        PluginVersion version = claimedVersion(PluginSubmitSource.NPM);
        StagedPackage staged = staged(version, PluginSubmitSource.NPM);
        when(materializer.materializeForScan(version, "demo")).thenReturn(staged);
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(TrustCheckReport.incomplete(2, "tool", List.of("scanner reported errors")));

        worker.process(version);

        verify(state).failVersionScan(eq(VERSION_ID), eq(1),
                eq(PluginScanDecision.SCAN_FAILED_CODE), eq(PluginScanDecision.SCAN_FAILED_CODE),
                any(Instant.class));
        verify(state, never()).completeVersionScan(anyLong(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("an expired callback is ignored instead of aborting the dispatch loop")
    void staleAttemptIsIgnored() {
        PluginVersion version = claimedVersion(PluginSubmitSource.NPM);
        StagedPackage staged = staged(version, PluginSubmitSource.NPM);
        when(materializer.materializeForScan(version, "demo")).thenReturn(staged);
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(TrustCheckReport.incomplete(2, "tool", List.of("scanner reported errors")));
        doThrow(new DomainConflictException("PLUGIN_SCAN_STALE_ATTEMPT", 1))
                .when(state).failVersionScan(anyLong(), anyInt(), anyString(), anyString(), any());

        assertThatCode(() -> worker.process(version)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a stale callback must not swallow an unrelated conflict")
    void unrelatedConflictStillPropagates() {
        PluginVersion version = claimedVersion(PluginSubmitSource.NPM);
        StagedPackage staged = staged(version, PluginSubmitSource.NPM);
        when(materializer.materializeForScan(version, "demo")).thenReturn(staged);
        when(scanner.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(TrustCheckReport.incomplete(2, "tool", List.of("scanner reported errors")));
        doThrow(new DomainConflictException("PLUGIN_VERSION_COORDINATE_MISMATCH", 1))
                .when(state).failVersionScan(anyLong(), anyInt(), anyString(), anyString(), any());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> worker.process(version))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    @DisplayName("a claim query failure does not kill the scheduler")
    void claimFailureIsContained() {
        when(state.claimVersionScanBatch(anyString(), anyInt()))
                .thenThrow(new IllegalStateException("database unavailable"));

        assertThatCode(() -> worker.runOnce()).doesNotThrowAnyException();
    }

    @Test
    void ownerIdFitsTheLeaseColumn() {
        assertThat(PluginWorkerIdentity.ownerId()).isNotBlank().hasSizeLessThanOrEqualTo(64);
    }

    private PluginVersion claimedVersion(PluginSubmitSource source) {
        PluginVersion version = PluginVersion.newSubmission(PLUGIN_ID, "1.0.0",
                source == PluginSubmitSource.GIT ? PluginSourceType.GIT : PluginSourceType.NPM,
                source, "author");
        ReflectionTestUtils.setField(version, "id", VERSION_ID);
        version.claimScan(Instant.now(), Duration.ofMinutes(5), "worker");
        return version;
    }

    private StagedPackage staged(PluginVersion version, PluginSubmitSource source) {
        return new StagedPackage(VERSION_ID, "demo", "1.0.0", PluginSourceType.NPM, source,
                workRoot.resolve("version-41-abc").resolve("package.tgz"),
                "plugin/staging/41/package.tgz", 7L, "sha512", null, "# demo",
                "{\"name\":\"demo\"}", null, null, null);
    }
}
