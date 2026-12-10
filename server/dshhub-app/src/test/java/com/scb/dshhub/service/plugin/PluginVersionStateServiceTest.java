package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginPublicationTask;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiver;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.scan.ScanReportStatus;
import com.scb.dshhub.domain.plugin.scan.TrustCheckReport;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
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
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 版本状态机的持久化口径（design §4.2 / §5.2 / §5.3）。
 *
 * <p>扫描结束后的三条分支都在这里被钉住：
 * <ul>
 *   <li>红线未放行：报告落库、版本停在 {@code UPLOADED}，<b>不建任务、不标脏索引</b>；</li>
 *   <li>需审核：{@code PENDING_REVIEW} + 审核任务 + 事件，制品留在暂存区；</li>
 *   <li>免审：npm/git 直接 {@code PUBLISHED} 并指向上架版本；上传型登记持久化代发任务。</li>
 * </ul>
 */
class PluginVersionStateServiceTest {

    private static final long PLUGIN_ID = 31L;
    private static final long VERSION_ID = 41L;
    private static final long NAMESPACE_ID = 1L;
    private static final long REPORT_ID = 88L;
    private static final String SHA512 = "sha512-value";

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-25T10:00:00Z"), ZoneOffset.UTC);

    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private PluginPublicationTaskRepository publicationTasks;
    private PluginScanReportRepository reports;
    private PluginScanWaiverRepository waivers;
    private PluginIndexStateRepository indexStates;
    private ReviewTaskRepository reviewTasks;
    private AuditLogService auditLogService;
    private PluginVersionStateService service;

    @BeforeEach
    void setUp() {
        plugins = mock(PluginRepository.class);
        versions = mock(PluginVersionRepository.class);
        publicationTasks = mock(PluginPublicationTaskRepository.class);
        reports = mock(PluginScanReportRepository.class);
        waivers = mock(PluginScanWaiverRepository.class);
        indexStates = mock(PluginIndexStateRepository.class);
        reviewTasks = mock(ReviewTaskRepository.class);
        auditLogService = mock(AuditLogService.class);

        when(reviewTasks.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(reports.findByVersionIdAndAttempt(anyLong(), anyInt())).thenReturn(Optional.empty());
        when(reports.save(any(PluginScanReport.class))).thenAnswer(invocation -> {
            PluginScanReport saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", REPORT_ID);
            return saved;
        });
        when(indexStates.findById((short) 1)).thenReturn(Optional.of(PluginIndexState.seeded()));

        service = new PluginVersionStateService(plugins, versions, publicationTasks, reports, waivers,
                indexStates, mock(PluginIconStorePort.class), mock(PluginAvatarUploadService.class),
                auditLogService,
                mock(RequestIdAccessor.class), new PluginSubmitRetryPolicy(5), clock,
                reviewTasks, mock(org.springframework.context.ApplicationEventPublisher.class));
    }

    // ---- 扫描轮次 ----

    @Test
    void scanClaimAdvancesTheAttemptUnderALease() {
        PluginVersion version = draftVersion(PluginSubmitSource.NPM);
        when(versions.findDispatchableScans(any(Instant.class), eq(3))).thenReturn(List.of(version));

        assertThat(service.claimVersionScanBatch("worker-1", 3)).containsExactly(version);
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCANNING);
        assertThat(version.getScanAttempt()).isEqualTo(1);
        assertThat(version.getScanLeaseOwner()).isEqualTo("worker-1");
        verify(versions).flush();
    }

    @Test
    @DisplayName("RED without a waiver persists evidence, stays UPLOADED and creates no work")
    void redWithoutWaiverStaysUploaded() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of("install-script"), Map.of(),
                "fingerprint", "tool", 2, 5L);

        service.completeVersionScan(VERSION_ID, 1, staged(PluginSubmitSource.NPM), report,
                new PluginScanDecision().judge(report));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.UPLOADED);
        assertThat(version.getScanReportId()).isEqualTo(REPORT_ID);
        assertThat(version.getScanVerdict()).isEqualTo(PluginScanVerdict.RED);
        verify(reports).save(Mockito.argThat(row -> row.getPluginVersionId().equals(VERSION_ID)
                && row.getAttemptNo() == 1
                && row.getVerdict() == PluginScanVerdict.RED));
        verify(publicationTasks, never()).save(any());
        verify(reviewTasks, never()).save(any());
        verify(indexStates, never()).save(any());
    }

    @Test
    @DisplayName("a waived RED in a review-required namespace stops at PENDING_REVIEW")
    void waivedRedInReviewNamespaceWaitsForReview() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of("install-script"), Map.of(),
                "fingerprint", "tool", 2, 5L);
        when(waivers.findByFingerprint("demo", "1.0.0", "fingerprint")).thenReturn(Optional.of(effectiveWaiver()));

        service.completeVersionScan(VERSION_ID, 1, staged(PluginSubmitSource.NPM), report,
                new PluginScanDecision().judge(report));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
        assertThat(version.isScanWaived()).isTrue();
        verify(reviewTasks).save(any(ReviewTask.class));
        verify(publicationTasks, never()).save(any());
    }

    @Test
    @DisplayName("a waived RED on a PRIVATE version stops at UPLOADED and waits for confirm-publish")
    void waivedRedOnPrivateVersionWaitsForConfirmation() {
        PluginVersion version = scanningVersion(PluginSubmitSource.ZIP, PluginVisibility.PRIVATE);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of("install-script"), Map.of(),
                "fingerprint", "tool", 2, 5L);
        when(waivers.findByFingerprint("demo", "1.0.0", "fingerprint")).thenReturn(Optional.of(effectiveWaiver()));

        service.completeVersionScan(VERSION_ID, 1, staged(PluginSubmitSource.ZIP), report,
                new PluginScanDecision().judge(report));

        // 与技能侧同构：私有版本扫描通过只是可确认，不代表已上架。
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.UPLOADED);
        assertThat(version.isScanWaived()).isTrue();
        verify(publicationTasks, never()).save(any());
        verify(reviewTasks, never()).save(any());
        verify(indexStates, never()).save(any());
    }

    @Test
    @DisplayName("a waived RED with SUPER_ADMIN auto publish still queues the upload publication")
    void waivedRedWithAutoPublishQueuesPublication() {
        PluginVersion version = scanningVersion(PluginSubmitSource.ZIP);
        version.setAutoPublish(true);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of("install-script"), Map.of(),
                "fingerprint", "tool", 2, 5L);
        when(waivers.findByFingerprint("demo", "1.0.0", "fingerprint")).thenReturn(Optional.of(effectiveWaiver()));

        service.completeVersionScan(VERSION_ID, 1, staged(PluginSubmitSource.ZIP), report,
                new PluginScanDecision().judge(report));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        verify(publicationTasks).save(Mockito.argThat(task -> task.getPluginVersionId().equals(VERSION_ID)));
        verify(indexStates, never()).save(any());
    }

    @Test
    @DisplayName("CLEAR + npm with SUPER_ADMIN auto publish lists the version in the same transaction")
    void clearNpmAutoPublishListsImmediately() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);
        version.setAutoPublish(true);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);

        service.completeVersionScan(VERSION_ID, 1, staged(PluginSubmitSource.NPM), report,
                new PluginScanDecision().judge(report));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHED);
        assertThat(version.getPublishedAt()).isNotNull();
        verify(publicationTasks, never()).save(any());
        verify(indexStates).save(any(PluginIndexState.class));
    }

    @Test
    @DisplayName("the presentation typed on the publish page becomes the snapshot override")
    void portalPresentationFromSourcePayloadBecomesTheOverride() {
        PluginVersion version = scanningVersion(PluginSubmitSource.ZIP);
        version.setSourcePayload(PluginSubmitPayload.withPresentation(
                PluginSubmitPayload.archive("demo.zip", PluginVisibility.PUBLIC),
                "门户标题", "门户简介", "# 门户概览"));
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);
        when(versions.findPublishedByPluginIdIn(List.of(PLUGIN_ID))).thenReturn(List.of());

        service.completeVersionScan(VERSION_ID, 1,
                staged(PluginSubmitSource.ZIP,
                        "{\"name\":\"demo\",\"description\":\"包内描述\",\"frontmatter\":{}}"),
                report, new PluginScanDecision().judge(report));

        // 受理时填的展示信息必须赢过包内值，否则用户改了名字却在市场上看到包名。
        assertThat(version.getParsedMetadataJson())
                .contains("\"displayNameOverride\":\"门户标题\"")
                .contains("\"shortDescriptionOverride\":\"门户简介\"")
                .contains("\"overviewOverride\":\"# 门户概览\"");
    }

    @Test
    @DisplayName("a new version inherits the portal presentation of the version already listed")
    void newVersionInheritsPresentationFromTheLatestPublishedVersion() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);
        when(versions.findPublishedByPluginIdIn(List.of(PLUGIN_ID)))
                .thenReturn(List.of(publishedVersion("0.9.0",
                        "{\"name\":\"demo\",\"shortDescriptionOverride\":\"门户简介\",\"overviewOverride\":\"门户概览\"}")));

        service.completeVersionScan(VERSION_ID, 1,
                staged(PluginSubmitSource.NPM, "{\"name\":\"demo\",\"description\":\"包内描述\"}"),
                report, new PluginScanDecision().judge(report));

        assertThat(version.getParsedMetadataJson())
                .contains("\"shortDescriptionOverride\":\"门户简介\"")
                .contains("\"overviewOverride\":\"门户概览\"")
                .contains("\"presentationInheritedFrom\":\"0.9.0\"");
    }

    @Test
    @DisplayName("a package that declares its own overview is not overwritten by inheritance")
    void packageDeclaredOverviewBlocksInheritance() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);
        when(versions.findPublishedByPluginIdIn(List.of(PLUGIN_ID)))
                .thenReturn(List.of(publishedVersion("0.9.0",
                        "{\"name\":\"demo\",\"shortDescriptionOverride\":\"门户简介\"}")));

        service.completeVersionScan(VERSION_ID, 1,
                staged(PluginSubmitSource.NPM,
                        "{\"name\":\"demo\",\"frontmatter\":{\"dsh\":{\"overview\":\"包内概览\"}}}"),
                report, new PluginScanDecision().judge(report));

        // 没有继承发生就不重写快照：原样落库，避免为了补 null 键把作者写的内容重新序列化一遍。
        assertThat(version.getParsedMetadataJson())
                .isEqualTo("{\"name\":\"demo\",\"frontmatter\":{\"dsh\":{\"overview\":\"包内概览\"}}}")
                .doesNotContain("门户简介");
    }

    @Test
    @DisplayName("with no listed predecessor the snapshot is written as parsed")
    void noPredecessorLeavesTheSnapshotUntouched() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);

        service.completeVersionScan(VERSION_ID, 1, staged(PluginSubmitSource.NPM), report,
                new PluginScanDecision().judge(report));

        assertThat(version.getParsedMetadataJson()).isEqualTo("{\"name\":\"demo\"}");
    }

    @Test
    @DisplayName("CLEAR + git with SUPER_ADMIN auto publish schedules a publication task")
    void clearGitAutoPublishQueuesPublication() {
        PluginVersion version = scanningVersion(PluginSubmitSource.GIT);
        version.setAutoPublish(true);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);

        service.completeVersionScan(VERSION_ID, 1, staged(PluginSubmitSource.GIT), report,
                new PluginScanDecision().judge(report));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        verify(publicationTasks).save(Mockito.argThat(task -> task.getPluginVersionId().equals(VERSION_ID)));
        verify(indexStates, never()).save(any());
    }

    @Test
    @DisplayName("CLEAR + upload with SUPER_ADMIN auto publish schedules a durable publication task")
    void clearUploadAutoPublishQueuesPublication() {
        PluginVersion version = scanningVersion(PluginSubmitSource.ZIP);
        version.setAutoPublish(true);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);

        service.completeVersionScan(VERSION_ID, 1, staged(PluginSubmitSource.ZIP), report,
                new PluginScanDecision().judge(report));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        verify(publicationTasks).save(Mockito.argThat(task -> task.getPluginVersionId().equals(VERSION_ID)));
        verify(indexStates, never()).save(any());
    }

    @Test
    @DisplayName("CLEAR on a PRIVATE version stops at UPLOADED without review or publication")
    void clearPrivateVersionWaitsForConfirmation() {
        PluginVersion version = scanningVersion(PluginSubmitSource.ZIP, PluginVisibility.PRIVATE);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);

        service.completeVersionScan(VERSION_ID, 1, staged(PluginSubmitSource.ZIP), report,
                new PluginScanDecision().judge(report));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.UPLOADED);
        verify(publicationTasks, never()).save(any());
        verify(reviewTasks, never()).save(any());
        verify(indexStates, never()).save(any());
    }

    @Test
    @DisplayName("a review-required CLEAR enqueues a frozen version review instead of listing")
    void reviewRequiredClearCreatesTheReviewTask() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);

        service.completeVersionScan(VERSION_ID, 1, staged(PluginSubmitSource.NPM), report,
                new PluginScanDecision().judge(report));

        ArgumentCaptor<ReviewTask> task = ArgumentCaptor.forClass(ReviewTask.class);
        verify(reviewTasks).save(task.capture());
        assertThat(task.getValue().getSubjectType()).isEqualTo(ReviewSubjectType.PLUGIN_VERSION);
        assertThat(task.getValue().getSubjectId()).isEqualTo(PLUGIN_ID);
        assertThat(task.getValue().getSubjectVersionId()).isEqualTo(VERSION_ID);
        assertThat(task.getValue().getSubjectVersion()).isEqualTo("1.0.0");
        assertThat(task.getValue().getSubmittedBy()).isEqualTo("user-1");
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
        verify(indexStates, never()).save(any());
    }

    @Test
    @DisplayName("an expired callback cannot append a report to the current attempt")
    void expiredScanCannotAppendAReport() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);
        version.failScan(1);
        version.beginScan();
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);

        assertThatThrownBy(() -> service.completeVersionScan(VERSION_ID, 1, staged(PluginSubmitSource.NPM),
                report, new PluginScanDecision().judge(report)))
                .hasMessage("PLUGIN_SCAN_STALE_ATTEMPT");
        verify(reports, never()).save(any());
        assertThat(version.getScanAttempt()).isEqualTo(2);
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCANNING);
    }

    @Test
    @DisplayName("a callback carrying different bytes than the accepted package is rejected")
    void coordinateMismatchIsRejected() {
        scanningVersion(PluginSubmitSource.NPM);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint", "tool", 2, 5L);
        StagedPackage tampered = new StagedPackage(VERSION_ID, "demo", "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.NPM, null, "plugin/staging/41/package.tgz", 7L, "other-sha",
                null, null, "{}", null, null, null);

        assertThatThrownBy(() -> service.completeVersionScan(VERSION_ID, 1, tampered, report,
                new PluginScanDecision().judge(report)))
                .hasMessage("PLUGIN_VERSION_COORDINATE_MISMATCH");
        verify(reports, never()).save(any());
    }

    @Test
    @DisplayName("a scan failure stores a FAILED report with no verdict")
    void scanFailureStoresFailedReportWithoutVerdict() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);

        service.failVersionScan(VERSION_ID, 1, "PLUGIN_SCAN_FAILED", "scanner offline", null);

        ArgumentCaptor<PluginScanReport> captor = ArgumentCaptor.forClass(PluginScanReport.class);
        verify(reports).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(ScanReportStatus.FAILED);
        assertThat(captor.getValue().getVerdict()).isNull();
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCAN_FAILED);
    }

    @Test
    @DisplayName("a retryable scan failure keeps the attempt budget open")
    void retryableScanFailureSchedulesTheNextAttempt() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);
        Instant retryAt = Instant.now(clock).plusSeconds(2);

        service.failVersionScan(VERSION_ID, 1, "PLUGIN_SCAN_TIMEOUT", "timeout", retryAt);

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCAN_FAILED);
        assertThat(version.getScanNextAttemptAt()).isEqualTo(retryAt);
    }

    // ---- 代发任务 ----

    @Test
    void publicationTaskClaimRecordsOwnerBeforeNetworkWork() {
        PluginPublicationTask task = new PluginPublicationTask(VERSION_ID, Instant.now(clock));
        when(publicationTasks.findClaimable(Instant.now(clock), 2)).thenReturn(List.of(task));

        assertThat(service.claimPublicationTasks("worker-a", 2)).containsExactly(task);
        assertThat(task.getStatus()).isEqualTo("CLAIMED");
        assertThat(task.getLeaseOwner()).isEqualTo("worker-a");
        verify(publicationTasks).save(task);
    }

    @Test
    void queuedVersionListingPublishesAndMarksTheIndexDirty() {
        PluginVersion version = queuedVersion(PluginSubmitSource.ZIP);
        Plugin plugin = plugin();
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin));

        service.markQueuedVersionListed(VERSION_ID, staged(PluginSubmitSource.ZIP));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHED);
        assertThat(version.getPublishedAt()).isNotNull();
        verify(indexStates).save(any(PluginIndexState.class));
        // 容器状态恒为 ACTIVE；「已上架」由此刻写入的 latestVersionId 派生。
        assertThat(plugin.getStatus()).isEqualTo(PluginStatus.ACTIVE);
        assertThat(plugin.isPublished()).isTrue();
    }

    @Test
    @DisplayName("a retryable publication failure advances the counter but keeps PUBLISHING")
    void queuedVersionRetryAdvancesOnlyTheCounter() {
        PluginVersion version = queuedVersion(PluginSubmitSource.ZIP);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));

        service.markQueuedVersionRetry(VERSION_ID, "PLUGIN_NPM_REGISTRY_UNREACHABLE",
                Instant.now(clock).plusSeconds(4));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(version.getPublishAttempt()).isEqualTo(1);
        assertThat(version.getPublishError()).isNull();
        assertThat(version.getNextAttemptAt()).isEqualTo(Instant.now(clock).plusSeconds(4));
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditLogService).record(eq("user-1"), eq("PLUGIN_PUBLISH_RETRY"), eq("PLUGIN_VERSION"),
                eq(VERSION_ID), any(), any(), any(), detail.capture());
        assertThat(detail.getValue()).contains("PLUGIN_NPM_REGISTRY_UNREACHABLE");
    }

    @Test
    @DisplayName("a stopped publication keeps the sanitized reason and never reverts the verdict")
    void queuedVersionFailureStopsWithoutRevertingTheVerdict() {
        PluginVersion version = queuedVersion(PluginSubmitSource.ZIP);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));

        service.markQueuedVersionFailed(VERSION_ID, "PLUGIN_NPM_UNAUTHORIZED");

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISH_FAILED);
        assertThat(version.getPublishError()).isEqualTo("PLUGIN_NPM_UNAUTHORIZED");
        assertThat(version.getScanVerdict()).isEqualTo(PluginScanVerdict.CLEAR);
        verify(auditLogService).record(eq("user-1"), eq("PLUGIN_PUBLISH_FAILED"), eq("PLUGIN_VERSION"),
                eq(VERSION_ID), any(), any(), any(), any());
    }

    @Test
    @DisplayName("completing a publication task also lists the version")
    void completingAPublicationTaskListsTheVersion() {
        PluginVersion version = queuedVersion(PluginSubmitSource.ZIP);
        PluginPublicationTask task = new PluginPublicationTask(VERSION_ID, Instant.now(clock));
        task.claim("worker-a", Instant.now(clock), java.time.Duration.ofMinutes(5));
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin()));
        when(publicationTasks.findByVersionId(VERSION_ID)).thenReturn(Optional.of(task));

        service.completePublicationTask(VERSION_ID, "worker-a", staged(PluginSubmitSource.ZIP));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHED);
        assertThat(task.getStatus()).isEqualTo("DONE");
        verify(publicationTasks).save(task);
    }

    // ---- helpers ----

    private Plugin plugin() {
        return plugin(PluginVisibility.PUBLIC);
    }

    private Plugin plugin(PluginVisibility visibility) {
        Plugin plugin = new Plugin(NAMESPACE_ID, "demo", "demo", "user-1", visibility);
        ReflectionTestUtils.setField(plugin, "id", PLUGIN_ID);
        return plugin;
    }

    private PluginVersion draftVersion(PluginSubmitSource source) {
        PluginVersion version = PluginVersion.newSubmission(PLUGIN_ID, "1.0.0",
                source == PluginSubmitSource.GIT ? PluginSourceType.GIT : PluginSourceType.NPM,
                source, "user-1");
        ReflectionTestUtils.setField(version, "id", VERSION_ID);
        version.setSha512(SHA512);
        return version;
    }

    /** A version claimed for its first scan attempt, as the worker would see it. */
    private PluginVersion scanningVersion(PluginSubmitSource source) {
        return scanningVersion(source, PluginVisibility.PUBLIC);
    }

    private PluginVersion scanningVersion(PluginSubmitSource source, PluginVisibility visibility) {
        PluginVersion version = draftVersion(source);
        version.claimScan(Instant.now(), java.time.Duration.ofMinutes(5), "worker-1");
        when(versions.findByIdForUpdate(VERSION_ID)).thenReturn(Optional.of(version));
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin(visibility)));
        return version;
    }

    private PluginVersion queuedVersion(PluginSubmitSource source) {
        PluginVersion version = draftVersion(source);
        int attempt = version.beginScan();
        version.attachScanReport(REPORT_ID, PluginScanVerdict.CLEAR);
        version.finishScan(attempt, false);
        version.queueInternalPublication();
        return version;
    }

    private PluginScanWaiver effectiveWaiver() {
        PluginScanWaiver waiver = new PluginScanWaiver("demo", "1.0.0", "fingerprint", "admin", "accepted risk");
        ReflectionTestUtils.setField(waiver, "id", 5L);
        return waiver;
    }

    private StagedPackage staged(PluginSubmitSource source) {
        return staged(source, "{\"name\":\"demo\"}");
    }

    private StagedPackage staged(PluginSubmitSource source, String parsedMetadataJson) {
        return new StagedPackage(VERSION_ID, "demo", "1.0.0", PluginSourceType.NPM, source, null,
                "plugin/staging/41/package.tgz", 7L, SHA512, null, "# demo",
                parsedMetadataJson, null, null, null);
    }

    /** 上一已上架版本，只用于版本继承取数。 */
    private PluginVersion publishedVersion(String version, String parsedMetadataJson) {
        PluginVersion previous = PluginVersion.newSubmission(PLUGIN_ID, version, PluginSourceType.NPM,
                PluginSubmitSource.NPM, "user-1");
        ReflectionTestUtils.setField(previous, "id", 42L);
        previous.setParsedMetadataJson(parsedMetadataJson);
        return previous;
    }
}
