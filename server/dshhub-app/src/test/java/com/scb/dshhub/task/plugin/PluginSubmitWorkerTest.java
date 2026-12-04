package com.scb.dshhub.task.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.scan.PluginScanAdapterException;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginSubmitStatus;
import com.scb.dshhub.domain.plugin.scan.PluginTrustScanPort;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.scan.TrustCheckReport;
import com.scb.dshhub.service.plugin.PluginPackageMaterializer;
import com.scb.dshhub.service.plugin.PluginSubmitStateService;
import com.scb.dshhub.service.plugin.StagedPackage;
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
 *   <li>唯一索引冲突 / 重复投递一律<b>幂等收敛为 {@code PUBLISHED}</b>，而不是报错。</li>
 * </ul>
 */
class PluginSubmitWorkerTest {

    private static final long SUBMISSION_ID = 7L;
    private static final long VERSION_ID = 77L;
    private static final int MAX_ATTEMPTS = 5;

    @TempDir
    Path workRoot;

    private PluginSubmitStateService state;
    private PluginPackageMaterializer materializer;
    private PluginTrustScanPort scanPort;
    private NpmRegistryPort npmRegistry;
    private PluginSubmitWorker worker;

    @BeforeEach
    void setUp() {
        state = Mockito.mock(PluginSubmitStateService.class);
        materializer = Mockito.mock(PluginPackageMaterializer.class);
        scanPort = Mockito.mock(PluginTrustScanPort.class);
        npmRegistry = Mockito.mock(NpmRegistryPort.class);
        worker = new PluginSubmitWorker(state, materializer, scanPort, new PluginScanDecision(),
                npmRegistry, new PluginSubmitRetryPolicy(MAX_ATTEMPTS), 20);
    }

    @Test
    @DisplayName("RED without a waiver only writes SCAN_RED: no version, no publish, no index dirt")
    void redBuildsNothing() {
        PluginSubmit submission = submission(PluginSubmitSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmitSource.NPM));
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
        PluginSubmit submission = submission(PluginSubmitSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmitSource.NPM));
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
        PluginSubmit submission = submission(PluginSubmitSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmitSource.NPM));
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
    @DisplayName("CLEAR + upload publishes the scanned bytes and then converges to PUBLISHED")
    void clearUploadPublishes() {
        PluginSubmit submission = submission(PluginSubmitSource.ZIP);
        claimTimes(submission, 1);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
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
        PluginSubmit submission = submission(PluginSubmitSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmitSource.NPM));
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
        PluginSubmit submission = submission(PluginSubmitSource.NPM);
        claimTimes(submission, 2);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmitSource.NPM));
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
        PluginSubmit submission = submission(PluginSubmitSource.NPM);
        claimTimes(submission, MAX_ATTEMPTS);
        assertThat(submission.getAttemptCount()).isEqualTo(MAX_ATTEMPTS);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmitSource.NPM));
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
        PluginSubmit submission = submission(PluginSubmitSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmitSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenThrow(PluginScanAdapterException.nonRetryable(
                        "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID", "package.json does not match"));

        worker.process(submission);

        verify(state, never()).retryLater(anyLong(), any(), anyString());
        verify(state).failTerminal(eq(SUBMISSION_ID), eq("PLUGIN_VALIDATION_PACKAGE_JSON_INVALID"), anyString());
    }

    @Test
    @DisplayName("a unique-index conflict converges to PUBLISHED instead of failing")
    void uniqueIndexConflictConverges() {
        PluginSubmit submission = submission(PluginSubmitSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmitSource.NPM));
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
    @DisplayName("a failed convergence retries instead of pretending the submission is PUBLISHED")
    void failedConvergenceRetries() {
        PluginSubmit submission = submission(PluginSubmitSource.NPM);
        claimTimes(submission, 1);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmitSource.NPM));
        when(scanPort.scan(any(), anyString(), anyString(), anyString()))
                .thenReturn(report(List.of(), List.of()));
        when(state.saveReport(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(42L);
        when(state.markScanPassed(anyLong(), any(), anyLong(), any(), anyBoolean(), anyBoolean()))
                .thenThrow(new DataIntegrityViolationException("uq_plugin_version"));
        // 收敛二次确认失败：同 name@version 没有已上架的记录可指，绝不能谎报 PUBLISHED。
        when(state.convergeToListed(SUBMISSION_ID)).thenReturn(false);

        worker.process(submission);

        verify(state).convergeToListed(SUBMISSION_ID);
        verify(state).retryLater(eq(SUBMISSION_ID), any(), eq(PluginScanDecision.SCAN_FAILED_CODE));
        verify(state, never()).failTerminal(anyLong(), anyString(), anyString());
        verify(state, never()).markPublishedAfterUpload(anyLong(), any(), any(), any(), anyBoolean());
        assertThat(submission.getStatus()).isNotEqualTo(PluginSubmitStatus.PUBLISHED);
    }

    @Test
    @DisplayName("a failed convergence on the last attempt becomes terminal")
    void failedConvergenceOnLastAttemptFailsTerminal() {
        PluginSubmit submission = submission(PluginSubmitSource.NPM);
        claimTimes(submission, MAX_ATTEMPTS);
        when(state.load(SUBMISSION_ID)).thenReturn(submission);
        when(state.findListed(anyString(), anyString())).thenReturn(Optional.empty());
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmitSource.NPM));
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
        assertThat(submission.getStatus()).isNotEqualTo(PluginSubmitStatus.PUBLISHED);
    }

    @Test
    @DisplayName("a duplicate delivery converges before any materialisation work happens")
    void duplicateDeliveryConvergesEarly() {
        PluginSubmit submission = submission(PluginSubmitSource.NPM);
        claimTimes(submission, 1);
        PluginSubmit alreadyListed = submission(PluginSubmitSource.NPM);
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
        assertThat(PluginSubmitWorker.ownerId()).isNotBlank().hasSizeLessThanOrEqualTo(64);
    }

    // ---- 代发队列（design §4.6 / tasks.md T13）：审核通过 → APPROVED → worker 代发 ----

    @Test
    @DisplayName("queue dispatch: only upload-source rows are handed to the publication step")
    void queueSkipsNonUploadSources() {
        when(state.findPublishQueuedVersions(any(Instant.class), anyInt()))
                .thenReturn(List.of(queuedVersion(0)));
        when(state.findSubmissionByVersion(VERSION_ID))
                .thenReturn(Optional.of(submission(PluginSubmitSource.NPM)));

        worker.dispatchPublishQueue();

        verify(materializer, never()).materialize(any());
        verify(npmRegistry, never()).publish(any(), anyString(), anyString());
        verify(state, never()).markQueuedVersionListed(anyLong(), any());
        verify(state, never()).markQueuedVersionFailed(anyLong(), anyString());
        verify(state, never()).markQueuedVersionRetry(anyLong(), anyString(), any());
    }

    @Test
    @DisplayName("queue dispatch: 2xx lists the version with the very bytes it re-materialized")
    void queuePublishSuccessLists() {
        PluginVersion version = queuedVersion(0);
        PluginSubmit submission = submission(PluginSubmitSource.ZIP);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.findPublishQueuedVersions(any(Instant.class), anyInt())).thenReturn(List.of(version));
        when(state.findSubmissionByVersion(VERSION_ID)).thenReturn(Optional.of(submission));
        when(materializer.materialize(submission)).thenReturn(staged);

        worker.dispatchPublishQueue();

        // 被扫字节 = 被发字节：代发用的仍是暂存包那份字节。
        verify(npmRegistry).publish(staged.tarballPath(), "demo", "1.0.0");
        verify(state).markQueuedVersionListed(VERSION_ID, staged);
        verify(state, never()).markQueuedVersionFailed(anyLong(), anyString());
        verify(state, never()).markQueuedVersionRetry(anyLong(), anyString(), any());
        verify(materializer).cleanup(staged.tarballPath().getParent());
    }

    @Test
    @DisplayName("queue dispatch: a 409 duplicate publish converges via view-then-decide")
    void queueConflictConvergesThroughRegistryView() {
        PluginVersion version = queuedVersion(0);
        PluginSubmit submission = submission(PluginSubmitSource.ZIP);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.findPublishQueuedVersions(any(Instant.class), anyInt())).thenReturn(List.of(version));
        when(state.findSubmissionByVersion(VERSION_ID)).thenReturn(Optional.of(submission));
        when(materializer.materialize(submission)).thenReturn(staged);
        doThrow(new PluginApiException("PLUGIN_CONFLICT_VERSION_EXISTS",
                "plugin.error.versionExists", Map.of()))
                .when(npmRegistry).publish(any(), anyString(), anyString());
        when(npmRegistry.resolveMetadata("demo", "1.0.0"))
                .thenReturn(new com.scb.dshhub.domain.plugin.source.NpmPackageMetadata(
                        "demo", "1.0.0", Map.of(), "https://registry.example/demo/-/demo-1.0.0.tgz",
                        "sha512-" + java.util.Base64.getEncoder().encodeToString(new byte[64]), Map.of(), List.of()));

        worker.dispatchPublishQueue();

        // 私服上已有这份审过的包 → 收敛为已上架，不重试、不停机。
        verify(state).markQueuedVersionListed(VERSION_ID, null);
        verify(state, never()).markQueuedVersionFailed(anyLong(), anyString());
        verify(state, never()).markQueuedVersionRetry(anyLong(), anyString(), any());
    }

    @Test
    void queueConflictWithDifferentBytesStaysUnlisted() {
        PluginVersion version = queuedVersion(0);
        PluginSubmit submission = submission(PluginSubmitSource.ZIP);
        when(state.findSubmissionByVersion(VERSION_ID)).thenReturn(Optional.of(submission));
        when(materializer.materialize(submission)).thenReturn(staged(PluginSubmitSource.ZIP));
        doThrow(new PluginApiException("PLUGIN_CONFLICT_VERSION_EXISTS", "plugin.error.versionExists", Map.of()))
                .when(npmRegistry).publish(any(), anyString(), anyString());
        when(npmRegistry.resolveMetadata("demo", "1.0.0"))
                .thenReturn(new com.scb.dshhub.domain.plugin.source.NpmPackageMetadata(
                        "demo", "1.0.0", Map.of(), "https://registry.example/demo.tgz",
                        "sha512-different", Map.of(), List.of()));

        worker.publishQueuedVersion(version);

        verify(state).markQueuedVersionFailed(VERSION_ID, "PLUGIN_CONFLICT_VERSION_EXISTS");
        verify(state, never()).markQueuedVersionListed(anyLong(), any());
    }

    @Test
    @DisplayName("queue dispatch: a 409 without the artifact on the registry stops the version")
    void queueConflictWithoutArtifactStops() {
        PluginVersion version = queuedVersion(0);
        PluginSubmit submission = submission(PluginSubmitSource.ZIP);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.findPublishQueuedVersions(any(Instant.class), anyInt())).thenReturn(List.of(version));
        when(state.findSubmissionByVersion(VERSION_ID)).thenReturn(Optional.of(submission));
        when(materializer.materialize(submission)).thenReturn(staged);
        doThrow(new PluginApiException("PLUGIN_CONFLICT_VERSION_EXISTS",
                "plugin.error.versionExists", Map.of()))
                .when(npmRegistry).publish(any(), anyString(), anyString());
        when(npmRegistry.resolveMetadata("demo", "1.0.0"))
                .thenThrow(new PluginApiException("PLUGIN_NPM_PACKAGE_NOT_FOUND",
                        "plugin.error.npmPackageNotFound", Map.of()));

        worker.dispatchPublishQueue();

        verify(state).markQueuedVersionFailed(VERSION_ID, "PLUGIN_CONFLICT_VERSION_EXISTS");
        verify(state, never()).markQueuedVersionListed(anyLong(), any());
    }

    @Test
    @DisplayName("queue dispatch: a non-retryable 4xx stops the version with a sanitized reason")
    void queueNonRetryableFailureStops() {
        PluginVersion version = queuedVersion(0);
        PluginSubmit submission = submission(PluginSubmitSource.ZIP);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.findPublishQueuedVersions(any(Instant.class), anyInt())).thenReturn(List.of(version));
        when(state.findSubmissionByVersion(VERSION_ID)).thenReturn(Optional.of(submission));
        when(materializer.materialize(submission)).thenReturn(staged);
        doThrow(new PluginApiException("PLUGIN_NPM_UNAUTHORIZED", "plugin.error.npmUnauthorized",
                Map.of()))
                .when(npmRegistry).publish(any(), anyString(), anyString());

        worker.dispatchPublishQueue();

        // 只落稳定错误码（脱敏），不落私服响应细节；不重试、不假装上架。
        verify(state).markQueuedVersionFailed(VERSION_ID, "PLUGIN_NPM_UNAUTHORIZED");
        verify(state, never()).markQueuedVersionListed(anyLong(), any());
        verify(state, never()).markQueuedVersionRetry(anyLong(), anyString(), any());
    }

    @Test
    @DisplayName("queue dispatch: an unreachable registry schedules a backoff retry")
    void queueRetryableFailureSchedulesBackoff() {
        PluginVersion version = queuedVersion(0);
        PluginSubmit submission = submission(PluginSubmitSource.ZIP);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.findPublishQueuedVersions(any(Instant.class), anyInt())).thenReturn(List.of(version));
        when(state.findSubmissionByVersion(VERSION_ID)).thenReturn(Optional.of(submission));
        when(materializer.materialize(submission)).thenReturn(staged);
        doThrow(new PluginApiException("PLUGIN_NPM_REGISTRY_UNREACHABLE",
                "plugin.error.npmRegistryUnreachable", Map.of("retryable", true)))
                .when(npmRegistry).publish(any(), anyString(), anyString());

        worker.dispatchPublishQueue();

        ArgumentCaptor<Instant> nextAttemptAt = ArgumentCaptor.forClass(Instant.class);
        verify(state).markQueuedVersionRetry(eq(VERSION_ID),
                eq("PLUGIN_NPM_REGISTRY_UNREACHABLE"), nextAttemptAt.capture());
        // backoff(0) = 2^1 = 2 秒；断言落在 (now, now+3s) 的宽区间里，不钉死钟差。
        Instant now = Instant.now();
        assertThat(nextAttemptAt.getValue()).isAfter(now).isBefore(now.plusSeconds(3));
        verify(state, never()).markQueuedVersionFailed(anyLong(), anyString());
        verify(state, never()).markQueuedVersionListed(anyLong(), any());
    }

    @Test
    @DisplayName("queue dispatch: exhausting maxAttempts stops the version and warns")
    void queueExhaustionStopsWithAlert() {
        PluginVersion version = queuedVersion(MAX_ATTEMPTS - 1);
        PluginSubmit submission = submission(PluginSubmitSource.ZIP);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.findPublishQueuedVersions(any(Instant.class), anyInt())).thenReturn(List.of(version));
        when(state.findSubmissionByVersion(VERSION_ID)).thenReturn(Optional.of(submission));
        when(materializer.materialize(submission)).thenReturn(staged);
        doThrow(new PluginApiException("PLUGIN_NPM_REGISTRY_UNREACHABLE",
                "plugin.error.npmRegistryUnreachable", Map.of("retryable", true)))
                .when(npmRegistry).publish(any(), anyString(), anyString());

        worker.dispatchPublishQueue();

        verify(state).markQueuedVersionFailed(VERSION_ID, "PLUGIN_NPM_REGISTRY_UNREACHABLE");
        verify(state, never()).markQueuedVersionRetry(anyLong(), anyString(), any());
        verify(state, never()).markQueuedVersionListed(anyLong(), any());
    }

    @Test
    @DisplayName("queue dispatch: stopped rows wait for a manual retry and are never re-published")
    void queueSkipsStoppedRows() {
        PluginVersion version = queuedVersion(0);
        ReflectionTestUtils.setField(version, "publishError", "PLUGIN_NPM_UNAUTHORIZED");
        when(state.findPublishQueuedVersions(any(Instant.class), anyInt())).thenReturn(List.of(version));

        worker.dispatchPublishQueue();

        verify(state, never()).findSubmissionByVersion(anyLong());
        verify(npmRegistry, never()).publish(any(), anyString(), anyString());
        verify(state, never()).markQueuedVersionFailed(anyLong(), anyString());
    }

    private PluginVersion queuedVersion(int attemptCount) {
        PluginVersion version = new PluginVersion(1L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "user-1");
        ReflectionTestUtils.setField(version, "id", VERSION_ID);
        version.setSha512("00".repeat(64));
        version.markAwaitingReview();
        version.markApproved("reviewer-1");
        for (int attempt = 0; attempt < attemptCount; attempt++) {
            version.schedulePublishRetry(Instant.now().plusSeconds(60));
        }
        return version;
    }

    private PluginSubmit submission(PluginSubmitSource source) {
        PluginSubmit submission = new PluginSubmit(1L, "user-1", source, "demo", "1.0.0");
        ReflectionTestUtils.setField(submission, "id", SUBMISSION_ID);
        return submission;
    }

    private void claimTimes(PluginSubmit submission, int times) {
        Instant now = Instant.now();
        for (int attempt = 0; attempt < times; attempt++) {
            assertThat(submission.claim(now, Duration.ZERO, "test-owner")).isTrue();
        }
    }

    private StagedPackage staged(PluginSubmitSource source) {
        return new StagedPackage(SUBMISSION_ID, "demo", "1.0.0", PluginSourceType.NPM, source,
                workRoot.resolve("submission-7-abc").resolve("package.tgz"), "staging/7/package.tgz",
                1024L, "sha512-value", null, "# demo", Map.of("name", "demo"), null, null, null);
    }

    private TrustCheckReport report(List<String> redLines, List<String> capabilities) {
        return TrustCheckReport.ok(null, capabilities, redLines, Map.of(), "fingerprint", "tool", 2, 12L);
    }
}
