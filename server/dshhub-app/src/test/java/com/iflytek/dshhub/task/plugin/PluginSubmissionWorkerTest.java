package com.iflytek.dshhub.task.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.dshhub.domain.plugin.NpmRegistryPort;
import com.iflytek.dshhub.domain.plugin.PluginScanAdapterException;
import com.iflytek.dshhub.domain.plugin.PluginScanDecision;
import com.iflytek.dshhub.domain.plugin.PluginScanVerdict;
import com.iflytek.dshhub.domain.plugin.PluginSourceType;
import com.iflytek.dshhub.domain.plugin.PluginSubmission;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRetryPolicy;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionStatus;
import com.iflytek.dshhub.domain.plugin.PluginTrustScanPort;
import com.iflytek.dshhub.domain.plugin.TrustCheckReport;
import com.iflytek.dshhub.service.plugin.PluginPackageMaterializer;
import com.iflytek.dshhub.service.plugin.PluginSubmissionStateService;
import com.iflytek.dshhub.service.plugin.StagedPackage;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * worker 的分流与收敛（design §4.2 / §5.3）。
 *
 * <p>四裁决在这里被逐个走通，重点断言三条红线：
 * <ul>
 *   <li>{@code RED} 绝不建版本、绝不代发、绝不进入 {@code markScanPassed}（因此也不标脏索引）；</li>
 *   <li>{@code ERROR} 要么退避重试、要么在 {@code maxAttempts} 耗尽后终态；</li>
 *   <li>唯一索引冲突 / 重复投递一律<b>幂等收敛为 {@code LISTED}</b>，而不是报错。</li>
 * </ul>
 */
class PluginSubmissionWorkerTest {

    private static final long SUBMISSION_ID = 7L;
    private static final int MAX_ATTEMPTS = 5;

    @TempDir
    Path workRoot;

    private PluginSubmissionStateService state;
    private PluginPackageMaterializer materializer;
    private PluginTrustScanPort scanPort;
    private NpmRegistryPort npmRegistry;
    private PluginSubmissionWorker worker;

    @BeforeEach
    void setUp() {
        state = Mockito.mock(PluginSubmissionStateService.class);
        materializer = Mockito.mock(PluginPackageMaterializer.class);
        scanPort = Mockito.mock(PluginTrustScanPort.class);
        npmRegistry = Mockito.mock(NpmRegistryPort.class);
        worker = new PluginSubmissionWorker(state, materializer, scanPort, new PluginScanDecision(),
                npmRegistry, new PluginSubmissionRetryPolicy(MAX_ATTEMPTS), 20);
    }

    @Test
    @DisplayName("RED without a waiver only writes SCAN_RED: no version, no publish, no index dirt")
    void redBuildsNothing() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmissionSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(report(List.of("install-script"), List.of()));
        when(state.saveReport(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(42L);
        when(state.hasEffectiveWaiver(submission, "fingerprint")).thenReturn(false);

        worker.process(submission);

        verify(state).markScanRed(eq(SUBMISSION_ID), eq(42L), eq(PluginScanDecision.RED_LINE_CODE), any());
        verify(state, never()).markScanPassed(anyLong(), any(), any(), any(), anyBoolean(), anyBoolean());
        verify(npmRegistry, never()).publish(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("RED with an effective waiver continues to the listing branch")
    void redWithWaiverContinues() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmissionSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(report(List.of("install-script"), List.of()));
        when(state.saveReport(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(42L);
        when(state.hasEffectiveWaiver(submission, "fingerprint")).thenReturn(true);
        when(state.markScanPassed(anyLong(), any(), anyLong(), any(), eq(true), eq(false))).thenReturn(true);

        worker.process(submission);

        verify(state, never()).markScanRed(anyLong(), anyLong(), anyString(), any());
        verify(state).markScanPassed(eq(SUBMISSION_ID), any(), eq(42L), any(), eq(true), eq(false));
    }

    @Test
    @DisplayName("CLEAR + npm lists directly and never reaches the publication step")
    void clearNpmListsDirectly() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmissionSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(report(List.of(), List.of()));
        when(state.saveReport(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(42L);
        when(state.markScanPassed(anyLong(), any(), anyLong(), any(), eq(false), eq(false))).thenReturn(true);

        worker.process(submission);

        ArgumentCaptor<PluginScanDecision.ScanJudgement> captor =
                ArgumentCaptor.forClass(PluginScanDecision.ScanJudgement.class);
        verify(state).markScanPassed(eq(SUBMISSION_ID), any(), eq(42L), captor.capture(), eq(false), eq(false));
        assertThat(captor.getValue().outcome()).isEqualTo(PluginScanDecision.ScanOutcome.CLEAR);
        assertThat(captor.getValue().verdict()).isEqualTo(PluginScanVerdict.CLEAR);
        verify(npmRegistry, never()).publish(any(), anyString(), anyString());
        verify(state, never()).markPublishedAfterUpload(anyLong(), any(), any(), any(), anyBoolean());
    }

    @Test
    @DisplayName("CLEAR + upload publishes the scanned bytes and then converges to LISTED")
    void clearUploadPublishes() {
        PluginSubmission submission = submission(PluginSubmissionSource.ZIP);
        claimTimes(submission, 1);
        StagedPackage staged = staged(PluginSubmissionSource.ZIP);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged);
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(report(List.of(), List.of()));
        when(state.saveReport(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(42L);
        when(state.markScanPassed(anyLong(), any(), anyLong(), any(), eq(false), eq(false))).thenReturn(false);

        worker.process(submission);

        // 被扫字节 = 被发字节：两处拿到的是同一个文件路径。
        verify(npmRegistry).publish(staged.tarballPath(), "demo", "1.0.0");
        verify(state).markPublishedAfterUpload(eq(SUBMISSION_ID), eq(staged), eq(42L), any(), eq(false));
        verify(materializer).cleanup(staged.tarballPath().getParent());
    }

    @Test
    @DisplayName("REVIEW still lists (capabilities are disclosed, not blocking)")
    void reviewStillLists() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmissionSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(report(List.of(), List.of("fs-write")));
        when(state.saveReport(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(42L);
        when(state.markScanPassed(anyLong(), any(), anyLong(), any(), eq(false), eq(false))).thenReturn(true);

        worker.process(submission);

        ArgumentCaptor<PluginScanDecision.ScanJudgement> captor =
                ArgumentCaptor.forClass(PluginScanDecision.ScanJudgement.class);
        verify(state).markScanPassed(eq(SUBMISSION_ID), any(), eq(42L), captor.capture(), eq(false), eq(false));
        assertThat(captor.getValue().outcome()).isEqualTo(PluginScanDecision.ScanOutcome.REVIEW);
    }

    @Test
    @DisplayName("an ERROR verdict retries with exponential backoff before the attempt budget runs out")
    void errorRetriesBeforeExhaustion() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        claimTimes(submission, 2);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmissionSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(TrustCheckReport.incomplete(2, "tool", List.of("scanner reported errors")));
        when(state.saveReport(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(42L);

        worker.process(submission);

        ArgumentCaptor<Duration> delay = ArgumentCaptor.forClass(Duration.class);
        verify(state).retryLater(eq(SUBMISSION_ID), delay.capture(), eq(PluginScanDecision.SCAN_FAILED_CODE));
        assertThat(delay.getValue()).isEqualTo(Duration.ofSeconds(4));
        verify(state, never()).failTerminal(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("an ERROR verdict becomes terminal once maxAttempts is reached")
    void errorFailsTerminalWhenExhausted() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        claimTimes(submission, MAX_ATTEMPTS);
        assertThat(submission.getAttemptCount()).isEqualTo(MAX_ATTEMPTS);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmissionSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(TrustCheckReport.incomplete(2, "tool", List.of("scanner reported errors")));
        when(state.saveReport(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(42L);

        worker.process(submission);

        verify(state, never()).retryLater(anyLong(), any(), anyString());
        verify(state).failTerminal(eq(SUBMISSION_ID), eq(PluginScanDecision.SCAN_FAILED_CODE), anyString());
    }

    @Test
    @DisplayName("a non-retryable scanner rejection terminates on the first attempt")
    void nonRetryableScanFailureTerminatesImmediately() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmissionSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenThrow(PluginScanAdapterException.nonRetryable(
                        "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID", "package.json does not match"));

        worker.process(submission);

        verify(state, never()).retryLater(anyLong(), any(), anyString());
        verify(state).failTerminal(eq(SUBMISSION_ID), eq("PLUGIN_VALIDATION_PACKAGE_JSON_INVALID"), anyString());
    }

    @Test
    @DisplayName("a unique-index conflict converges to LISTED instead of failing")
    void uniqueIndexConflictConverges() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmissionSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(report(List.of(), List.of()));
        when(state.saveReport(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(42L);
        when(state.markScanPassed(anyLong(), any(), anyLong(), any(), anyBoolean(), anyBoolean()))
                .thenThrow(new DataIntegrityViolationException("uq_plugin_version"));
        when(state.convergeToListed(SUBMISSION_ID)).thenReturn(true);

        worker.process(submission);

        verify(state).convergeToListed(SUBMISSION_ID);
        verify(state, never()).failTerminal(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("a failed convergence retries instead of pretending the submission is LISTED")
    void failedConvergenceRetries() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmissionSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(report(List.of(), List.of()));
        when(state.saveReport(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(42L);
        when(state.markScanPassed(anyLong(), any(), anyLong(), any(), anyBoolean(), anyBoolean()))
                .thenThrow(new DataIntegrityViolationException("uq_plugin_version"));
        // 收敛二次确认失败：同 name@version 没有已上架的记录可指，绝不能谎报 LISTED。
        when(state.convergeToListed(SUBMISSION_ID)).thenReturn(false);

        worker.process(submission);

        verify(state).convergeToListed(SUBMISSION_ID);
        verify(state).retryLater(eq(SUBMISSION_ID), any(), eq(PluginScanDecision.SCAN_FAILED_CODE));
        verify(state, never()).failTerminal(anyLong(), anyString(), anyString());
        verify(state, never()).markPublishedAfterUpload(anyLong(), any(), any(), any(), anyBoolean());
        assertThat(submission.getStatus()).isNotEqualTo(PluginSubmissionStatus.LISTED);
    }

    @Test
    @DisplayName("a failed convergence on the last attempt becomes terminal")
    void failedConvergenceOnLastAttemptFailsTerminal() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        claimTimes(submission, MAX_ATTEMPTS);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmissionSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(report(List.of(), List.of()));
        when(state.saveReport(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(42L);
        when(state.markScanPassed(anyLong(), any(), anyLong(), any(), anyBoolean(), anyBoolean()))
                .thenThrow(new DataIntegrityViolationException("uq_plugin_version"));
        when(state.convergeToListed(SUBMISSION_ID)).thenReturn(false);

        worker.process(submission);

        verify(state).convergeToListed(SUBMISSION_ID);
        verify(state, never()).retryLater(anyLong(), any(), anyString());
        verify(state).failTerminal(eq(SUBMISSION_ID), eq(PluginScanDecision.SCAN_FAILED_CODE), anyString());
        assertThat(submission.getStatus()).isNotEqualTo(PluginSubmissionStatus.LISTED);
    }

    @Test
    @DisplayName("a duplicate delivery converges before any materialisation work happens")
    void duplicateDeliveryConvergesEarly() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        claimTimes(submission, 1);
        PluginSubmission alreadyListed = submission(PluginSubmissionSource.NPM);
        ReflectionTestUtils.setField(alreadyListed, "id", 99L);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.of(alreadyListed));
        when(state.convergeToListed(SUBMISSION_ID)).thenReturn(true);

        worker.process(submission);

        verify(materializer, never()).materialize(any());
        verify(scanPort, never()).scan(any(), anyString(), anyString(), anyString());
        verify(state, never()).markMaterialising(anyLong());
    }

    @Test
    @DisplayName("the lease owner id always fits the 64 character column")
    void ownerIdFitsTheColumn() {
        assertThat(PluginSubmissionWorker.ownerId()).isNotBlank().hasSizeLessThanOrEqualTo(64);
    }

    private PluginSubmission submission(PluginSubmissionSource source) {
        PluginSubmission submission = new PluginSubmission(1L, "user-1", source, "demo", "1.0.0");
        ReflectionTestUtils.setField(submission, "id", SUBMISSION_ID);
        return submission;
    }

    private void claimTimes(PluginSubmission submission, int times) {
        Instant now = Instant.now();
        for (int attempt = 0; attempt < times; attempt++) {
            assertThat(submission.claim(now, Duration.ZERO, "test-owner")).isTrue();
        }
    }

    private StagedPackage staged(PluginSubmissionSource source) {
        return new StagedPackage(SUBMISSION_ID, "demo", "1.0.0", PluginSourceType.NPM, source,
                workRoot.resolve("submission-7-abc").resolve("package.tgz"), "staging/7/package.tgz",
                1024L, "sha512-value", null, "# demo", Map.of("name", "demo"), null, null, null);
    }

    private TrustCheckReport report(List<String> redLines, List<String> capabilities) {
        return TrustCheckReport.ok(null, capabilities, redLines, Map.of(), "fingerprint", "tool", 2, 12L);
    }
}
