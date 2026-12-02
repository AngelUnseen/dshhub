package com.iflytek.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginIconStorePort;
import com.iflytek.dshhub.domain.plugin.PluginIndexState;
import com.iflytek.dshhub.domain.plugin.PluginIndexStateRepository;
import com.iflytek.dshhub.domain.plugin.PluginRepository;
import com.iflytek.dshhub.domain.plugin.PluginScanDecision;
import com.iflytek.dshhub.domain.plugin.PluginScanReport;
import com.iflytek.dshhub.domain.plugin.PluginScanReportRepository;
import com.iflytek.dshhub.domain.plugin.PluginScanVerdict;
import com.iflytek.dshhub.domain.plugin.PluginScanWaiverRepository;
import com.iflytek.dshhub.domain.plugin.PluginSubmission;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRepository;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRetryPolicy;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionStatus;
import com.iflytek.dshhub.domain.plugin.PluginSourceType;
import com.iflytek.dshhub.domain.plugin.PluginVersion;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVersionStatus;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.domain.review.ReviewSubjectType;
import com.iflytek.dshhub.domain.review.ReviewTask;
import com.iflytek.dshhub.domain.review.ReviewTaskRepository;
import com.iflytek.dshhub.domain.plugin.ScanReportStatus;
import com.iflytek.dshhub.domain.plugin.TrustCheckReport;
import com.iflytek.dshhub.observability.RequestIdAccessor;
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
class PluginSubmissionStateServiceTest {

    private static final long SUBMISSION_ID = 5L;

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-25T10:00:00Z"), ZoneOffset.UTC);

    private PluginSubmissionRepository submissions;
    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private PluginScanReportRepository reports;
    private PluginIndexStateRepository indexStates;
    private ReviewTaskRepository reviewTasks;
    private PluginSubmissionStateService service;
    private PluginSubmission submission;

    @BeforeEach
    void setUp() {
        submissions = Mockito.mock(PluginSubmissionRepository.class);
        plugins = Mockito.mock(PluginRepository.class);
        versions = Mockito.mock(PluginVersionRepository.class);
        reports = Mockito.mock(PluginScanReportRepository.class);
        indexStates = Mockito.mock(PluginIndexStateRepository.class);
        reviewTasks = Mockito.mock(ReviewTaskRepository.class);

        submission = new PluginSubmission(1L, "user-1", PluginSubmissionSource.NPM, "demo", "1.0.0");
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
        service = new PluginSubmissionStateService(submissions, plugins, versions, reports,
                Mockito.mock(PluginScanWaiverRepository.class), indexStates,
                Mockito.mock(NamespaceRepository.class), Mockito.mock(NamespaceMemberRepository.class),
                Mockito.mock(PluginIconStorePort.class), new PluginScanDecision(),
                Mockito.mock(AuditLogService.class), Mockito.mock(RequestIdAccessor.class),
                new PluginSubmissionRetryPolicy(5), environment, clock, reviewTasks);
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
        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.SCAN_RED);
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
        when(plugins.findActiveByPackageName("demo")).thenReturn(Optional.of(plugin));
        when(versions.save(any(PluginVersion.class))).thenAnswer(invocation -> {
            PluginVersion version = invocation.getArgument(0);
            ReflectionTestUtils.setField(version, "id", 41L);
            return version;
        });
        var staged = new StagedPackage(SUBMISSION_ID, "demo", "1.0.0", PluginSourceType.NPM,
                PluginSubmissionSource.NPM, null, "staged-package", 7L, "sha512-value",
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
        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.REVIEW_PENDING);
        verify(versions, Mockito.atLeastOnce()).save(Mockito.argThat(
                version -> version.getStatus() == PluginVersionStatus.REVIEW_PENDING));
        verify(indexStates, never()).save(any());
    }

    @Test
    @DisplayName("convergence without an already-listed twin reports failure instead of lying")
    void convergenceWithoutListedTwinReturnsFalse() {
        when(submissions.findListedByPackageNameAndVersion("demo", "1.0.0")).thenReturn(Optional.empty());

        assertThat(service.convergeToListed(SUBMISSION_ID)).isFalse();
        assertThat(submission.getStatus()).isNotEqualTo(PluginSubmissionStatus.LISTED);
    }
}
