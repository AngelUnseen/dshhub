package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginSubmitStatus;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.plugin.scan.ScanReportStatus;
import com.scb.dshhub.domain.plugin.scan.TrustCheckReport;
import com.scb.dshhub.observability.RequestIdAccessor;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.core.env.Environment;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 红线与 fail-closed 的持久化口径（design §5.3 / §9.4）。
 *
 * <p>两条不能违反的口径在这里被钉住：
 * <ol>
 *   <li>{@code RED} 终态<b>不建版本、不产生制品、不标脏索引</b>，但报告必须落库（否则"当时为什么拦"没有对象可绑）；</li>
 *   <li>{@code ERROR} 落 {@code FAILED} 报告且 {@code verdict} 为 {@code null}
 *       （{@code ck_plugin_scan_report_verdict} 只收 {@code clear/review/red}）。</li>
 * </ol>
 */
class PluginSubmitStateServiceTest {

    private static final long SUBMISSION_ID = 5L;

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-25T10:00:00Z"), ZoneOffset.UTC);

    private PluginSubmitRepository submissions;
    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private PluginScanReportRepository reports;
    private PluginIndexStateRepository indexStates;
    private ReviewTaskRepository reviewTasks;
    private AuditLogService auditLogService;
    private PluginSubmitStateService service;
    private PluginSubmit submission;

    @BeforeEach
    void setUp() {
        submissions = Mockito.mock(PluginSubmitRepository.class);
        plugins = Mockito.mock(PluginRepository.class);
        versions = Mockito.mock(PluginVersionRepository.class);
        reports = Mockito.mock(PluginScanReportRepository.class);
        indexStates = Mockito.mock(PluginIndexStateRepository.class);
        reviewTasks = Mockito.mock(ReviewTaskRepository.class);
        when(reviewTasks.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        submission = new PluginSubmit(1L, "user-1", PluginSubmitSource.NPM, "demo", "1.0.0");
        ReflectionTestUtils.setField(submission, "id", SUBMISSION_ID);
        when(submissions.findById(SUBMISSION_ID)).thenReturn(Optional.of(submission));
        when(reports.findBySubmissionIdAndAttempt(anyLong(), anyInt())).thenReturn(Optional.empty());
        when(reports.save(any(PluginScanReport.class))).thenAnswer(invocation -> {
            PluginScanReport saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 88L);
            return saved;
        });
        when(indexStates.findById((short) 1)).thenReturn(Optional.of(PluginIndexState.seeded()));

        Environment environment = Mockito.mock(Environment.class);
        when(environment.getProperty("dshhub.plugin.npm.registry-url", "")).thenReturn("");
        auditLogService = Mockito.mock(AuditLogService.class);
        service = new PluginSubmitStateService(submissions, plugins, versions, reports,
                Mockito.mock(PluginScanWaiverRepository.class), indexStates,
                Mockito.mock(NamespaceRepository.class), Mockito.mock(NamespaceMemberRepository.class),
                Mockito.mock(PluginIconStorePort.class), new PluginScanDecision(),
                auditLogService, Mockito.mock(RequestIdAccessor.class),
                new PluginSubmitRetryPolicy(5), environment, clock, reviewTasks, Mockito.mock(org.springframework.context.ApplicationEventPublisher.class));
    }

    @Test
    @DisplayName("RED persists the report but creates no version, no artifact and no index dirt")
    void redPersistsOnlyTheReport() {
        submission.toMaterializing();
        submission.toScanning();
        PluginScanDecision.ScanJudgement judgement = new PluginScanDecision()
                .judge(TrustCheckReport.ok(null, List.of(), List.of("install-script"), Map.of(),
                        "fingerprint", "tool", 2, 5L));
        assertThat(judgement.outcome()).isEqualTo(PluginScanDecision.ScanOutcome.RED);

        Long reportId = service.saveReport(SUBMISSION_ID, TrustCheckReport.ok(null, List.of(),
                        List.of("install-script"), Map.of(), "fingerprint", "tool", 2, 5L),
                judgement, "sha512-value", 5);
        service.markScanRed(SUBMISSION_ID, reportId, PluginScanDecision.RED_LINE_CODE, judgement);

        assertThat(reportId).isEqualTo(88L);
        assertThat(submission.getStatus()).isEqualTo(PluginSubmitStatus.SCAN_RED);
        assertThat(submission.getPluginId()).isNull();
        assertThat(submission.getPluginVersionId()).isNull();
        assertThat(submission.getScanReportId()).isEqualTo(88L);
        verify(versions, never()).save(any());
        verify(plugins, never()).save(any());
        verify(indexStates, never()).save(any());
    }

    @Test
    @DisplayName("an ERROR judgement is stored as FAILED with a null verdict")
    void errorJudgementIsStoredAsFailedWithoutVerdict() {
        submission.toMaterializing();
        submission.toScanning();
        TrustCheckReport report = TrustCheckReport.incomplete(2, "tool", List.of("directory is empty"));
        PluginScanDecision.ScanJudgement judgement = new PluginScanDecision().judge(report);
        assertThat(judgement.isError()).isTrue();

        service.saveReport(SUBMISSION_ID, report, judgement, "sha512-value", 0);

        ArgumentCaptor<PluginScanReport> captor = ArgumentCaptor.forClass(PluginScanReport.class);
        verify(reports).save(captor.capture());
        PluginScanReport saved = captor.getValue();
        assertThat(saved.getStatus()).isEqualTo(ScanReportStatus.FAILED);
        assertThat(saved.getVerdict()).isNull();
    }

    @Test
    @DisplayName("a CLEAR judgement is stored as SUCCESS with its verdict")
    void clearJudgementIsStoredAsSuccess() {
        submission.toMaterializing();
        submission.toScanning();
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 7L);
        PluginScanDecision.ScanJudgement judgement = new PluginScanDecision().judge(report);

        service.saveReport(SUBMISSION_ID, report, judgement, "sha512-value", 7);

        ArgumentCaptor<PluginScanReport> captor = ArgumentCaptor.forClass(PluginScanReport.class);
        verify(reports).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(ScanReportStatus.SUCCESS);
        assertThat(captor.getValue().getVerdict()).isEqualTo(PluginScanVerdict.CLEAR);
        assertThat(captor.getValue().getTarballSha512()).isEqualTo("sha512-value");
    }

    @Test
    void reviewRequiredScanEnqueuesTheFrozenPluginVersionWithoutListingIt() {
        submission.toMaterializing();
        submission.toScanning();
        Plugin plugin = new Plugin(1L, "demo", "demo", "user-1", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 31L);
        when(plugins.findLockedActiveByPackageName("demo")).thenReturn(Optional.of(plugin));
        when(versions.save(any(PluginVersion.class))).thenAnswer(invocation -> {
            PluginVersion version = invocation.getArgument(0);
            ReflectionTestUtils.setField(version, "id", 41L);
            return version;
        });
        var staged = new StagedPackage(SUBMISSION_ID, "demo", "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.NPM, null, "staged-package", 7L, "sha512-value",
                null, null, Map.of(), null, null, null);
        var judgement = new PluginScanDecision().judge(TrustCheckReport.ok(null, List.of(), List.of(),
                Map.of(), "fingerprint", "tool", 2, 7L));

        assertThat(service.markScanPassed(SUBMISSION_ID, staged, 88L, judgement, false, true)).isFalse();

        var task = ArgumentCaptor.forClass(ReviewTask.class);
        verify(reviewTasks).save(task.capture());
        assertThat(task.getValue().getSubjectType()).isEqualTo(ReviewSubjectType.PLUGIN_VERSION);
        assertThat(task.getValue().getSubjectId()).isEqualTo(31L);
        assertThat(task.getValue().getSubjectVersionId()).isEqualTo(41L);
        assertThat(task.getValue().getSubjectVersion()).isEqualTo("1.0.0");
        assertThat(task.getValue().getSubmittedBy()).isEqualTo("user-1");
        assertThat(task.getValue().getSkillVersionId()).isNull();
        assertThat(submission.getStatus()).isEqualTo(PluginSubmitStatus.PENDING_REVIEW);
        verify(versions, Mockito.atLeastOnce()).save(Mockito.argThat(
                version -> version.getStatus() == PluginVersionStatus.PENDING_REVIEW));
        verify(indexStates, never()).save(any());
    }

    @Test
    @DisplayName("convergence without an already-listed twin reports failure instead of lying")
    void convergenceWithoutListedTwinReturnsFalse() {
        when(submissions.findListedByPackageNameAndVersion("demo", "1.0.0")).thenReturn(Optional.empty());

        assertThat(service.convergeToListed(SUBMISSION_ID)).isFalse();
        assertThat(submission.getStatus()).isNotEqualTo(PluginSubmitStatus.PUBLISHED);
    }

    @Test
    @DisplayName("免审 + git：与 npm 同一条直上分支（PUBLISHED），绝不误入代发队列")
    void gitSourceListsDirectlyWithoutPublishing() {
        PluginSubmit gitSubmission = new PluginSubmit(1L, "user-1",
                PluginSubmitSource.GIT, "demo", "1.0.0");
        ReflectionTestUtils.setField(gitSubmission, "id", SUBMISSION_ID);
        when(submissions.findById(SUBMISSION_ID)).thenReturn(Optional.of(gitSubmission));
        gitSubmission.toMaterializing();
        gitSubmission.toScanning();
        Plugin plugin = new Plugin(1L, "demo", "demo", "user-1", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 31L);
        when(plugins.findLockedActiveByPackageName("demo")).thenReturn(Optional.of(plugin));
        when(versions.save(any(PluginVersion.class))).thenAnswer(invocation -> {
            PluginVersion version = invocation.getArgument(0);
            ReflectionTestUtils.setField(version, "id", 41L);
            return version;
        });
        var staged = new StagedPackage(SUBMISSION_ID, "demo", "1.0.0", PluginSourceType.GIT,
                PluginSubmitSource.GIT, null, "staged-package", 7L, "sha512-value",
                null, null, Map.of(), null, null, null);
        var judgement = new PluginScanDecision().judge(TrustCheckReport.ok(null, List.of(), List.of(),
                Map.of(), "fingerprint", "tool", 2, 7L));

        assertThat(service.markScanPassed(SUBMISSION_ID, staged, 88L, judgement, false, false)).isTrue();

        verify(versions, Mockito.atLeastOnce()).save(Mockito.argThat(
                version -> version.getStatus() == PluginVersionStatus.PUBLISHED));
        assertThat(gitSubmission.getStatus()).isEqualTo(PluginSubmitStatus.PUBLISHED);
    }

    @Test
    @DisplayName("代发队列：成功把版本与提交一起收敛为 PUBLISHED，并标脏索引")
    void queuedVersionListingConvergesVersionAndSubmission() {
        PluginVersion version = approvedVersion();
        Plugin plugin = new Plugin(1L, "demo", "demo", "user-1", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 31L);
        when(versions.findById(41L)).thenReturn(Optional.of(version));
        when(plugins.findLockedById(31L)).thenReturn(Optional.of(plugin));
        submission.toMaterializing();
        submission.toScanning();
        submission.toReviewPending(31L, 41L);
        when(submissions.findByPluginVersionId(41L)).thenReturn(Optional.of(submission));
        var staged = new StagedPackage(SUBMISSION_ID, "demo", "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, null, "staged-package", 7L, "sha512-value",
                null, null, Map.of(), null, null, null);

        service.markQueuedVersionListed(41L, staged);

        verify(versions, Mockito.atLeastOnce()).save(Mockito.argThat(
                v -> v.getStatus() == PluginVersionStatus.PUBLISHED && v.getPublishTimestamp() != null));
        verify(indexStates).save(any(PluginIndexState.class));
        assertThat(submission.getStatus()).isEqualTo(PluginSubmitStatus.PUBLISHED);
        // 容器状态恒为 ACTIVE；「已上架」由此刻写入的 latestVersionId 派生。
        assertThat(plugin.getStatus()).isEqualTo(com.scb.dshhub.domain.plugin.PluginStatus.ACTIVE);
        assertThat(plugin.isPublished()).isTrue();
    }

    @Test
    @DisplayName("代发队列：可重试失败只推进计数与退避，审核结论不动")
    void queuedVersionRetryAdvancesTheMirrorOnly() {
        PluginVersion version = approvedVersion();
        when(versions.findById(41L)).thenReturn(Optional.of(version));
        when(submissions.findByPluginVersionId(41L)).thenReturn(Optional.empty());

        service.markQueuedVersionRetry(41L, "PLUGIN_NPM_REGISTRY_UNREACHABLE",
                Instant.now(clock).plusSeconds(4));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.APPROVED);
        assertThat(version.getPublishAttempt()).isEqualTo(1);
        assertThat(version.getPublishError()).isNull();
        var detail = ArgumentCaptor.forClass(String.class);
        Mockito.verify(auditLogService).record(eq("user-1"), eq("PLUGIN_PUBLISH_RETRY"),
                eq("PLUGIN_SUBMISSION"), eq(41L), any(), any(), any(), detail.capture());
        assertThat(detail.getValue()).contains("PLUGIN_NPM_REGISTRY_UNREACHABLE");
    }

    @Test
    @DisplayName("代发队列：停机写脱敏原因且停在 APPROVED（审核结论不回滚）")
    void queuedVersionFailureStopsWithoutRevertingTheVerdict() {
        PluginVersion version = approvedVersion();
        when(versions.findById(41L)).thenReturn(Optional.of(version));
        when(submissions.findByPluginVersionId(41L)).thenReturn(Optional.empty());

        service.markQueuedVersionFailed(41L, "PLUGIN_NPM_UNAUTHORIZED");

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.APPROVED);
        assertThat(version.getPublishError()).isEqualTo("PLUGIN_NPM_UNAUTHORIZED");
        Mockito.verify(auditLogService).record(eq("user-1"), eq("PLUGIN_PUBLISH_FAILED"),
                eq("PLUGIN_SUBMISSION"), eq(41L), any(), any(), any(), any());
    }

    private PluginVersion approvedVersion() {
        PluginVersion version = new PluginVersion(31L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "user-1");
        ReflectionTestUtils.setField(version, "id", 41L);
        version.markAwaitingReview();
        version.markApproved("reviewer-1");
        return version;
    }
}
