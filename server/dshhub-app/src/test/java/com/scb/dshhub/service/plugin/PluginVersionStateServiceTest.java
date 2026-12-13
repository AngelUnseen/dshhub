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
import com.scb.dshhub.domain.security.SecurityVerdict;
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
    private static final String SHA512 = "sha512-value";

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-25T10:00:00Z"), ZoneOffset.UTC);

    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private PluginPublicationTaskRepository publicationTasks;
    private PluginIndexStateRepository indexStates;
    private ReviewTaskRepository reviewTasks;
    private AuditLogService auditLogService;
    private org.springframework.context.ApplicationEventPublisher events;
    private PluginVersionStateService service;

    @BeforeEach
    void setUp() {
        plugins = mock(PluginRepository.class);
        versions = mock(PluginVersionRepository.class);
        publicationTasks = mock(PluginPublicationTaskRepository.class);
        indexStates = mock(PluginIndexStateRepository.class);
        reviewTasks = mock(ReviewTaskRepository.class);
        auditLogService = mock(AuditLogService.class);
        events = mock(org.springframework.context.ApplicationEventPublisher.class);

        when(reviewTasks.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(indexStates.findById((short) 1)).thenReturn(Optional.of(PluginIndexState.seeded()));

        service = new PluginVersionStateService(plugins, versions, publicationTasks,
                mock(com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository.class),
                mock(com.scb.dshhub.service.plugin.PluginVersionArtifactWriter.class),
                indexStates, mock(PluginIconStorePort.class), mock(PluginAvatarUploadService.class),
                auditLogService,
                mock(RequestIdAccessor.class), new PluginSubmitRetryPolicy(5), clock,
                reviewTasks, events);
    }

    // ---- 扫描轮次（统一运行时：结论进审计，版本只做状态迁移） ----

    @Test
    @DisplayName("直发 ZIP 从 UPLOADED 进入代发队列，完成代发前不标为 PUBLISHED")
    void directZipPublishQueuesFromUploaded() {
        PluginVersion version = draftVersion(PluginSubmitSource.ZIP);
        version.setStatus(PluginVersionStatus.UPLOADED);
        version.setAutoPublish(true);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin()));

        service.releaseDirectlyAtAcceptance(VERSION_ID);

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        // 退避时间属于任务行，版本行只记生命周期位置。
        verify(publicationTasks).save(any(PluginPublicationTask.class));
    }

    @Test
    @DisplayName("构建成功的直发版本在尾段进代发队列，而不是由 worker 手写状态")
    void buildTailQueuesADirectPublishVersion() {
        // 判定（要不要审核 / 是否直发）在受理时就冻结在版本行上，构建成功后尾段只是重新执行它：
        // 尾段自己写 PUBLISHING / PUBLISHED 会绕过代发任务与审计，与本方法以外的路径分叉。
        PluginVersion version = draftVersion(PluginSubmitSource.ZIP);
        version.setStatus(PluginVersionStatus.UPLOADED);
        version.setAutoPublish(true);
        version.setTarballKey("plugins/41/product.tgz");
        when(versions.findByIdForUpdate(VERSION_ID)).thenReturn(Optional.of(version));
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin()));

        service.applyBuildTail(VERSION_ID);

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        verify(publicationTasks).save(any(PluginPublicationTask.class));
        // 直发不建审核任务：队列里多一条没人要审的记录，审核员会当成待办。
        verify(reviewTasks, never()).save(any());
    }

    @Test
    @DisplayName("a clear scan on a reviewable version waits for review")
    void clearScanOnReviewableVersionWaitsForReview() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);

        service.completeScan(VERSION_ID, response(SecurityVerdict.SAFE));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
    }

    @Test
    @DisplayName("a clear scan on a private version returns to UPLOADED")
    void clearScanOnPrivateVersionReturnsToUploaded() {
        PluginVersion version = scanningVersion(PluginSubmitSource.ZIP, PluginVisibility.PRIVATE);

        service.completeScan(VERSION_ID, response(SecurityVerdict.SAFE));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.UPLOADED);
        verify(reviewTasks, never()).save(any());
    }

    @Test
    @DisplayName("a blocked verdict no longer gates the transition")
    void blockedVerdictNoLongerGatesTheTransition() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);

        service.completeScan(VERSION_ID, response(SecurityVerdict.BLOCKED));

        // 红线只进审计，不再阻断审核队列（技能侧同款语义）。
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
    }

    @Test
    @DisplayName("a direct-published version keeps its publication state during the audit")
    void directPublishKeepsItsState() {
        PluginVersion version = scanningVersion(PluginSubmitSource.ZIP);
        version.setAutoPublish(true);
        version.setStatus(PluginVersionStatus.PUBLISHING);

        service.completeScan(VERSION_ID, response(SecurityVerdict.SAFE));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        verify(publicationTasks, never()).save(any());
    }

    @Test
    @DisplayName("a failed attempt moves the version to SCAN_FAILED")
    void failScanMovesTheVersionToScanFailed() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);

        service.failScan(VERSION_ID, "scanner offline");

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCAN_FAILED);
    }

    @Test
    @DisplayName("a settled version ignores a late round")
    void settledVersionIgnoresALateRound() {
        PluginVersion version = scanningVersion(PluginSubmitSource.NPM);
        version.setStatus(PluginVersionStatus.PUBLISHED);

        service.completeScan(VERSION_ID, response(SecurityVerdict.SAFE));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHED);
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
        var task = new com.scb.dshhub.domain.plugin.PluginPublicationTask(VERSION_ID, Instant.now(clock));
        org.springframework.test.util.ReflectionTestUtils.setField(task, "attemptCount", 1);
        when(publicationTasks.findByVersionId(VERSION_ID)).thenReturn(Optional.of(task));

        service.markQueuedVersionRetry(VERSION_ID, "PLUGIN_NPM_REGISTRY_UNREACHABLE",
                Instant.now(clock).plusSeconds(4));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(task.getAttemptCount()).isEqualTo(1);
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

    // ---- 受理建审任务（团队免审资格捕获） ----

    @Test
    @DisplayName("受理时冻结团队免审资格：任务带上 grant，且不向审核员播报")
    void openReviewCapturesTeamGrantSilently() {
        PluginVersion version = draftVersion(PluginSubmitSource.NPM);
        version.setStatus(PluginVersionStatus.PENDING_REVIEW);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(plugins.findLockedById(PLUGIN_ID))
                .thenReturn(Optional.of(plugin(PluginVisibility.NAMESPACE_ONLY)));
        java.util.UUID grant = java.util.UUID.randomUUID();

        service.openReviewIfNeeded(VERSION_ID, NAMESPACE_ID, grant, true);

        var saved = org.mockito.ArgumentCaptor.forClass(ReviewTask.class);
        verify(reviewTasks).save(saved.capture());
        assertThat(saved.getValue().getAutoPublicationGrantId()).isEqualTo(grant);
        assertThat(saved.getValue().hasActiveAutoPublicationEligibility()).isTrue();
        assertThat(saved.getValue().getSubjectType())
                .isEqualTo(com.scb.dshhub.domain.review.ReviewSubjectType.PLUGIN_VERSION);
        // 有资格的任务只有降级到人工时才播报，免得审核员看到一条注定不会待办的通知。
        verify(events, never()).publishEvent(any());
    }

    @Test
    @DisplayName("没有资格的任务照旧播报审核提交事件")
    void openReviewWithoutGrantAnnounces() {
        PluginVersion version = draftVersion(PluginSubmitSource.NPM);
        version.setStatus(PluginVersionStatus.PENDING_REVIEW);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(plugins.findLockedById(PLUGIN_ID))
                .thenReturn(Optional.of(plugin(PluginVisibility.NAMESPACE_ONLY)));

        service.openReviewIfNeeded(VERSION_ID, NAMESPACE_ID);

        verify(events).publishEvent(any(com.scb.dshhub.domain.event.PluginReviewSubmittedEvent.class));
    }

    @Test
    @DisplayName("构建尾段重跑不会给同一个版本建出第二个待审任务")
    void openReviewIsIdempotentWhenAtaskIsAlreadyPending() {
        // 构建尾段可能被重跑（worker 崩溃后租约到期重投）。没有这道守卫，审核页会出现两条同版本记录，
        // 审核员点掉一条、另一条还挂着，版本永远回不到确定状态。
        PluginVersion version = draftVersion(PluginSubmitSource.NPM);
        version.setStatus(PluginVersionStatus.PENDING_REVIEW);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(plugins.findLockedById(PLUGIN_ID))
                .thenReturn(Optional.of(plugin(PluginVisibility.NAMESPACE_ONLY)));
        when(reviewTasks.findBySubjectTypeAndSubjectVersionIdAndStatus(
                com.scb.dshhub.domain.review.ReviewSubjectType.PLUGIN_VERSION, VERSION_ID,
                com.scb.dshhub.domain.review.ReviewTaskStatus.PENDING))
                .thenReturn(Optional.of(mock(ReviewTask.class)));

        service.openReviewIfNeeded(VERSION_ID, NAMESPACE_ID);

        verify(reviewTasks, never()).save(any());
        verify(events, never()).publishEvent(any());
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

    private static com.scb.dshhub.domain.security.SecurityScanResponse response(
            SecurityVerdict verdict) {
        return new com.scb.dshhub.domain.security.SecurityScanResponse("scan-1", verdict, 0,
                null, List.of(), 1.0, "fingerprint");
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
        version.beginScan();
        when(versions.findByIdForUpdate(VERSION_ID)).thenReturn(Optional.of(version));
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin(visibility)));
        return version;
    }

    private PluginVersion queuedVersion(PluginSubmitSource source) {
        PluginVersion version = draftVersion(source);
        version.setStatus(PluginVersionStatus.UPLOADED);
        version.queueInternalPublication();
        return version;
    }

    private StagedPackage staged(PluginSubmitSource source) {
        return staged(source, "{\"name\":\"demo\"}");
    }

    private StagedPackage staged(PluginSubmitSource source, String parsedMetadataJson) {
        return new StagedPackage(VERSION_ID, "demo", "1.0.0", PluginSourceType.NPM, source, null,
                "plugin/staging/41/package.tgz", 7L, SHA512, null,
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
