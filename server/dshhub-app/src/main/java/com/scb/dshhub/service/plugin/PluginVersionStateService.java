package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.DomainConflictException;


import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.event.PluginReviewSubmittedEvent;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginPublicationTask;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataJson;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRouting;
import com.scb.dshhub.domain.review.ReviewKind;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.observability.RequestIdAccessor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * worker 的持久化边界：每个方法都是一个短事务，网络调用留在事务之外。
 *
 * <p>运行时状态机、扫描轮次与代发任务都以 {@code plugin_version} 为键：这里不存在第二个
 * 状态载体，也没有「提交单」可回查。把"状态迁移 + 审计 + 索引标脏"放在同一个事务里，
 * 是为了让"版本说已上架"和"索引该重建"两件事不会只落一半；跨步骤的长操作
 * （读暂存包、扫描、代发）刻意留在事务外，否则一次 120s 的扫描会一直占着数据库连接。
 */
@Service
public class PluginVersionStateService implements com.scb.dshhub.domain.plugin.scan.PluginScanLifecyclePort {
    @org.springframework.beans.factory.annotation.Autowired
    private com.scb.dshhub.repository.PluginVisibilityQueryRepository visibilityRequests;

    private static final Logger log = LoggerFactory.getLogger(PluginVersionStateService.class);

    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginPublicationTaskRepository publicationTasks;
    private final com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository buildTasks;
    private final PluginVersionArtifactWriter artifactWriter;
    private final PluginIndexStateRepository indexStates;
    private final PluginIconStorePort iconStore;
    private final PluginAvatarUploadService avatarUploads;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final PluginSubmitRetryPolicy retryPolicy;
    private final Clock clock;
    private final ReviewTaskRepository reviewTasks;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PluginVersionStateService(PluginRepository plugins,
                                     PluginVersionRepository versions,
                                     PluginPublicationTaskRepository publicationTasks,
                                     com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository buildTasks,
                                     PluginVersionArtifactWriter artifactWriter,
                                     PluginIndexStateRepository indexStates,
                                     PluginIconStorePort iconStore,
                                     PluginAvatarUploadService avatarUploads,
                                     AuditLogService auditLogService,
                                     RequestIdAccessor requestIdAccessor,
                                     PluginSubmitRetryPolicy retryPolicy,
                                     Clock clock,
                                     ReviewTaskRepository reviewTasks,
                                     org.springframework.context.ApplicationEventPublisher events) {
        this.plugins = plugins;
        this.versions = versions;
        this.publicationTasks = publicationTasks;
        this.buildTasks = buildTasks;
        this.artifactWriter = artifactWriter;
        this.indexStates = indexStates;
        this.iconStore = iconStore;
        this.avatarUploads = avatarUploads;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.retryPolicy = retryPolicy;
        this.clock = clock;
        this.reviewTasks = reviewTasks;
        this.events = events;
    }

    /**
     * Opens the review task for a version that still needs one. Same rule as the skill side:
     * direct publish and private versions never get a task.
     */
    @Transactional
    public void openReviewIfNeeded(Long versionId, Long namespaceId) {
        openReviewIfNeeded(versionId, namespaceId, null, false);
    }

    /**
     * Opens the review task and captures team-only automatic publication eligibility on it.
     *
     * <p>Same shape as {@code SkillPublishService}: an eligible task does not announce itself, because
     * it only reaches the queue if automatic approval falls back. The grant is a snapshot taken at
     * submission; revocation after this point is handled by the handoff, not by rewriting the task.
     */
    @Transactional
    public void openReviewIfNeeded(Long versionId, Long namespaceId,
                                   java.util.UUID autoPublicationGrantId, boolean maySubmit) {
        PluginVersion version = requireVersion(versionId);
        Plugin plugin = plugins.findLockedById(version.getPluginId())
                .orElseThrow(() -> new IllegalStateException("plugin disappeared while opening review"));
        if (version.isAutoPublish() || !requiresReview(plugin)) {
            return;
        }
        // 幂等守卫：构建尾段可能被重跑（worker 崩溃后租约到期重投），
        // 没有这道判定就会为同一个版本建出第二个待审任务，审核页出现两条同版本记录。
        if (reviewTasks.findBySubjectTypeAndSubjectVersionIdAndStatus(
                com.scb.dshhub.domain.review.ReviewSubjectType.PLUGIN_VERSION, versionId,
                com.scb.dshhub.domain.review.ReviewTaskStatus.PENDING).isPresent()) {
            return;
        }
        ReviewTask task = ReviewTask.forPluginVersion(versionId, plugin.getId(),
                namespaceId, version.getVersion(), version.getCreatedBy(),
                ReviewKind.forVersionSubmission(versions.existsPublishedByPluginId(plugin.getId())));
        if (autoPublicationGrantId != null) {
            task.captureAutoPublicationEligibility(autoPublicationGrantId, maySubmit);
        }
        ReviewTask saved = reviewTasks.save(task);
        if (autoPublicationGrantId == null) {
            events.publishEvent(new PluginReviewSubmittedEvent(saved.getId(), namespaceId,
                    plugin.getPackageName(), version.getVersion(), Instant.now(clock)));
        }
    }

    /**
     * Direct publish at acceptance. The scan that follows is a post-publication audit, so the
     * version must be released before it — same order as the skill side's auto-publish flow.
     */
    @Transactional
    public void releaseDirectlyAtAcceptance(Long versionId) {
        PluginVersion version = requireVersion(versionId);
        Plugin plugin = plugins.findLockedById(version.getPluginId())
                .orElseThrow(() -> new IllegalStateException("plugin disappeared during acceptance"));
        requireAvailablePackage(plugin, plugin.getNamespaceId());
        if (version.getSubmissionSource().requiresPublication()) {
            version.queueInternalPublication();
            versions.save(version);
            publicationTasks.save(new PluginPublicationTask(versionId, Instant.now(clock)));
            recordVersion(version.getCreatedBy(), "PLUGIN_VERSION_PUBLISH_SCHEDULED", versionId,
                    Map.of("version", version.getVersion()));
            return;
        }
        version.markPublished(Instant.now(clock));
        versions.save(version);
        plugin.pointToLatestVersion(versionId);
        applyListedPresentation(plugin, version);
        avatarUploads.activate(version, plugin);
        plugins.save(plugin);
        markIndexDirty();
        recordVersion(version.getCreatedBy(), "PLUGIN_VERSION_LISTED", versionId,
                Map.of("version", version.getVersion()));
    }

    /**
     * Shared-runtime completion callback. The audit row is already written by
     * {@code SecurityScanService}; this keeps the version transition and the review follow-up in
     * one transaction. The verdict is deliberately not consulted — it only lives in the audit.
     */
    @Override
    @Transactional
    public void completeScan(Long versionId, com.scb.dshhub.domain.security.SecurityScanResponse response) {
        PluginVersion version = requireScanVersion(versionId);
        Plugin plugin = plugins.findLockedById(version.getPluginId())
                .orElseThrow(() -> new IllegalStateException("plugin disappeared during scan"));
        requireAvailablePackage(plugin, plugin.getNamespaceId());

        boolean reviewRequired = requiresReview(plugin) && !version.isAutoPublish();
        // Only the round that still owns the version may move it; a direct-publish version keeps
        // its publication state and only gains the audit.
        if (version.getStatus() == PluginVersionStatus.SCANNING) {
            version.completeScan(reviewRequired);
        }
        versions.save(version);

        if (reviewRequired && version.getStatus() == PluginVersionStatus.PENDING_REVIEW) {
            recordVersion(version.getCreatedBy(), "PLUGIN_VERSION_AWAITING_REVIEW", versionId,
                    Map.of("version", version.getVersion()));
            return;
        }
        if (!version.isAutoPublish()) {
            recordVersion(version.getCreatedBy(), "PLUGIN_VERSION_UPLOADED", versionId,
                    Map.of("version", version.getVersion()));
            return;
        }
        // Direct publish: the version was already released at acceptance, the scan is only an audit.
        recordVersion(version.getCreatedBy(), "PLUGIN_VERSION_LISTED", versionId,
                Map.of("version", version.getVersion()));
    }

    @Override
    @Transactional
    public void failScan(Long versionId, String failureReason) {
        PluginVersion version = requireScanVersion(versionId);
        if (version.getStatus() != PluginVersionStatus.SCANNING) {
            return;
        }
        version.failScan();
        versions.save(version);
        recordVersion(version.getCreatedBy(), "PLUGIN_SCAN_FAILED", versionId,
                Map.of("version", version.getVersion(), "errorCode", sanitize(failureReason)));
    }

    private static String sanitize(String value) {
        return value == null ? "PLUGIN_SCAN_FAILED" : truncate(value, 64);
    }

    @Transactional
    public List<PluginPublicationTask> claimPublicationTasks(String owner, int limit) {
        Instant now = Instant.now(clock);
        List<PluginPublicationTask> claimed = publicationTasks.findClaimable(now, Math.max(limit, 1));
        for (PluginPublicationTask task : claimed) {
            task.claim(owner, now, Duration.ofMinutes(5));
            publicationTasks.save(task);
        }
        return claimed;
    }

    // ------------------------------------------------------------------ 服务端构建

    /**
     * 认领一批构建任务（短事务）：认领即写租约，外部调用留在事务外。
     *
     * <p>租约必须长于一次构建的耗时，否则第二个副本会在「第一个还在跑」时把它接走，
     * 产出两份产物、两份审计。这条约束在 {@code PluginBuildProperties} 的构造器里挡住了。
     */
    @Transactional
    public List<com.scb.dshhub.domain.plugin.build.PluginBuildTask> claimBuildTasks(String owner, int limit,
                                                                                    Duration lease) {
        Instant now = Instant.now(clock);
        List<com.scb.dshhub.domain.plugin.build.PluginBuildTask> claimed =
                buildTasks.findClaimable(now, Math.max(limit, 1));
        for (com.scb.dshhub.domain.plugin.build.PluginBuildTask task : claimed) {
            task.claim(owner, now, lease);
            buildTasks.save(task);
        }
        return claimed;
    }

    @Transactional(readOnly = true)
    public PluginVersion loadBuildVersion(Long versionId) {
        return requireVersion(versionId);
    }

    /**
     * Tx2：写构建产物、补构建记录并让版本离开 {@code BUILDING}。
     *
     * <p>{@code fileCount}/{@code totalSize} 在这里由调用方传入（规范化时在内存里数出来的），
     * 不产生逐文件行——产物的逐文件视图没人核，也不该核；审核看的是源码行。
     *
     * <p>构建记录和产物在同一个事务里落：{@code tarballKey} 一旦写入就是可恢复点，重入会跳过
     * 构建直接走尾段；如果记录另开一个事务，那次写入失败就再也没机会补上。
     */
    @Transactional
    public void applyBuiltArtifact(Long versionId, byte[] tarball, int fileCount, long totalSize,
                                   Map<String, Object> buildInfo) {
        PluginVersion version = requireBuildVersion(versionId);
        PluginVersionArtifactWriter.WrittenArtifact artifact =
                artifactWriter.writeArtifact(versionId, tarball);
        version.recordArtifact(artifact.tarballKey(), artifact.tarballSizeBytes(), artifact.sha512(),
                fileCount, totalSize);
        if (buildInfo != null && !buildInfo.isEmpty()) {
            Map<String, Object> payload = new java.util.LinkedHashMap<>(version.getSourcePayload());
            Map<String, Object> build =
                    com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload.build(payload);
            build.putAll(buildInfo);
            version.setSourcePayload(
                    com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload.withBuild(payload, build));
        }
        version.completeBuild();
        versions.save(version);
    }

    /**
     * Tx3 的尾段：待审 / 直发判定，与受理时的条件一字不差，只是搬到了构建成功之后。
     *
     * <p>可重入：版本已经是 {@code PENDING_REVIEW} / {@code PUBLISHING} / {@code PUBLISHED} 时
     * 什么都不做；{@code openReviewIfNeeded} 自带「已有待审任务就不建」的守卫。
     */
    @Transactional
    public void applyBuildTail(Long versionId) {
        PluginVersion version = requireBuildVersion(versionId);
        if (version.getStatus() != PluginVersionStatus.UPLOADED) {
            return;
        }
        Plugin plugin = plugins.findLockedById(version.getPluginId())
                .orElseThrow(() -> new IllegalStateException("plugin disappeared after build"));
        if (version.isAutoPublish()) {
            releaseDirectlyAtAcceptance(versionId);
            return;
        }
        if (version.getRequestedVisibility() != com.scb.dshhub.domain.plugin.PluginVisibility.PRIVATE) {
            com.scb.dshhub.domain.plugin.build.PluginBuildTask task = buildTasks.findByVersionId(versionId)
                    .orElseThrow(() -> new IllegalStateException("build task disappeared"));
            openReviewIfNeeded(versionId, plugin.getNamespaceId(),
                    task.getAutoPublicationGrant(), task.isMaySubmit());
        }
    }

    /** 构建成功收尾：任务行 DONE + 审计，附带耗时与产物指纹供事后对账。 */
    @Transactional
    public void completeBuildTask(Long versionId, String owner, Map<String, Object> detail) {
        com.scb.dshhub.domain.plugin.build.PluginBuildTask task =
                requireBuildTask(versionId);
        PluginVersion version = requireVersion(versionId);
        task.complete(owner, Instant.now(clock));
        buildTasks.save(task);
        recordVersion(version.getCreatedBy(), "PLUGIN_BUILD_SUCCEEDED", versionId, detail);
    }

    /**
     * 可重试失败：版本仍是 {@code BUILDING}（作者看到的还是「构建中」），只推进任务行。
     *
     * <p>把可重试失败写成 {@code BUILD_FAILED} 再重试回 {@code BUILDING}，会让界面在两分钟里
     * 闪三次状态；退避期间保持 {@code BUILDING} 才是它真实的语义。
     */
    @Transactional
    public void retryBuildTask(Long versionId, String owner, String reason, Instant nextAttemptAt) {
        com.scb.dshhub.domain.plugin.build.PluginBuildTask task = requireBuildTask(versionId);
        task.retry(owner, Instant.now(clock), nextAttemptAt, reason);
        buildTasks.save(task);
        PluginVersion version = requireVersion(versionId);
        recordVersion(version.getCreatedBy(), "PLUGIN_BUILD_RETRY", versionId,
                Map.of("version", version.getVersion(),
                        "level", "warning",
                        "buildAttempt", task.getAttemptCount(),
                        "nextAttemptAt", nextAttemptAt.toString()));
    }

    /** 终态失败：版本落到 {@code BUILD_FAILED}，原因两处都记（任务行用于重试，版本行用于展示）。 */
    @Transactional
    public void failBuildTask(Long versionId, String owner, String reason) {
        com.scb.dshhub.domain.plugin.build.PluginBuildTask task = requireBuildTask(versionId);
        task.fail(owner, Instant.now(clock), reason);
        buildTasks.save(task);
        PluginVersion version = requireVersion(versionId);
        if (version.getStatus() == PluginVersionStatus.BUILDING) {
            version.failBuild(reason);
            versions.save(version);
        }
        recordVersion(version.getCreatedBy(), "PLUGIN_BUILD_FAILED", versionId,
                Map.of("version", version.getVersion(),
                        "reason", reason,
                        "buildAttempt", task.getAttemptCount()));
    }

    /**
     * 手动重试构建：{@code BUILD_FAILED → BUILDING}，任务行计数归零。
     *
     * <p>计数归零是有意的：作者改完构建脚本再点重试，不该被上一轮的次数直接判死。
     */
    @Transactional
    public void retryBuild(Long versionId, String actor,
                           com.scb.dshhub.service.AuditRequestContext context) {
        PluginVersion version = requireBuildVersion(versionId);
        if (version.getStatus() == PluginVersionStatus.BUILDING) {
            return; // 幂等：已经在构建了
        }
        com.scb.dshhub.domain.plugin.build.PluginBuildTask task = requireBuildTask(versionId);
        task.reset(Instant.now(clock));
        buildTasks.save(task);
        version.startBuild();
        versions.save(version);
        recordVersion(actor, "PLUGIN_BUILD_RESTARTED", versionId,
                Map.of("version", version.getVersion()), context);
    }

    private com.scb.dshhub.domain.plugin.build.PluginBuildTask requireBuildTask(Long versionId) {
        return buildTasks.findByVersionId(versionId)
                .orElseThrow(() -> new IllegalStateException("build task disappeared"));
    }

    /** 构建相关写入一律按版本行悲观锁串行，避免 worker 与手动重试同时改同一行。 */
    private PluginVersion requireBuildVersion(Long versionId) {
        return versions.findByIdForUpdate(versionId)
                .orElseThrow(() -> new IllegalStateException("plugin version not found: " + versionId));
    }

    @Transactional(readOnly = true)
    public PluginVersion loadPublicationVersion(Long versionId) {
        return requireVersion(versionId);
    }

    @Transactional(readOnly = true)
    public Plugin loadPublicationPlugin(Long pluginId) {
        return plugins.findById(pluginId)
                .orElseThrow(() -> new IllegalStateException("plugin disappeared during publication"));
    }

    @Transactional
    public void completePublicationTask(Long versionId, String owner, StagedPackage staged) {
        PluginPublicationTask task = requirePublicationTask(versionId);
        task.complete(owner, Instant.now(clock));
        markQueuedVersionListed(versionId, staged);
        publicationTasks.save(task);
    }

    @Transactional
    public void retryPublicationTask(Long versionId, String owner, String errorCode, Instant nextAttemptAt) {
        PluginPublicationTask task = requirePublicationTask(versionId);
        Instant now = Instant.now(clock);
        task.retry(owner, now, nextAttemptAt, errorCode);
        markQueuedVersionRetry(versionId, errorCode, nextAttemptAt);
        publicationTasks.save(task);
    }

    @Transactional
    public void failPublicationTask(Long versionId, String owner, String errorCode) {
        PluginPublicationTask task = requirePublicationTask(versionId);
        task.fail(owner, Instant.now(clock), errorCode);
        markQueuedVersionFailed(versionId, errorCode);
        publicationTasks.save(task);
    }

    private PluginPublicationTask requirePublicationTask(Long versionId) {
        return publicationTasks.findByVersionId(versionId)
                .orElseThrow(() -> new IllegalStateException("publication task disappeared"));
    }

    /**
     * 队列态代发成功（design §4.6 的 2xx 分支）：版本 {@code PUBLISHED} + {@code published_at}
     * + 插件上架/指向最新版本 + 图标（若尚未入库）+ {@code markDirty}，全部在同一事务。
     */
    @Transactional
    public void markQueuedVersionListed(Long versionId, StagedPackage staged) {
        PluginVersion version = requireVersion(versionId);
        Plugin plugin = plugins.findLockedById(version.getPluginId())
                .orElseThrow(() -> new IllegalStateException("plugin disappeared during publication"));
        requireAvailablePackage(plugin, plugin.getNamespaceId());
        if (visibilityRequests != null && visibilityRequests.pending(plugin.getId()).isPresent())
            throw new com.scb.dshhub.domain.shared.exception.DomainConflictException("error.skill.visibility.pending");
        version.markPublished(Instant.now(clock));
        versions.save(version);

        plugin.pointToLatestVersion(version.getId());
        applyListedPresentation(plugin, version);
        // 代发完成同样是「真正上架」：头像在这里落到公开图标存储。
        avatarUploads.activate(version, plugin);
        if (staged != null && staged.hasIcon() && plugin.getActiveAvatarId() == null && !"REMOVE".equals(version.getSourcePayload().get("avatarAction"))) {
            String avatarKey = iconStore.put(PluginMarketContract.pluginKey(plugin.getPackageName()),
                    staged.iconBytes(), staged.iconContentType());
            plugin.setActiveAvatarId(avatarKey);
        }
        plugins.save(plugin);
        markIndexDirty();

        Map<String, Object> detail = Map.of(
                "version", version.getVersion(),
                "packageName", plugin.getPackageName(),
                "sourceType", version.getSubmissionSource().dbValue());
        recordVersion(version.getCreatedBy(), "PLUGIN_VERSION_LISTED", versionId, detail);
        recordVersion(version.getCreatedBy(), "PLUGIN_LISTED", versionId, detail);
    }

    /**
     * 队列态可重试失败（design §4.6 的 5xx/网络分支）：版本仍停在 {@code PUBLISHING}，
     * 计数与退避时间只由任务行推进；审计 {@code PLUGIN_PUBLISH_RETRY}（warning 级语义）。
     */
    @Transactional
    public void markQueuedVersionRetry(Long versionId, String sanitizedErrorCode, Instant nextAttemptAt) {
        PluginVersion version = requireVersion(versionId);
        // 版本状态不变，无需回写：重试线索全部在 plugin_publication_task 上。
        PluginPublicationTask task = requirePublicationTask(versionId);
        recordVersion(version.getCreatedBy(), "PLUGIN_PUBLISH_RETRY", versionId,
                Map.of("version", version.getVersion(),
                        "errorCode", sanitizedErrorCode,
                        "level", "warning",
                        "publishAttempt", task.getAttemptCount(),
                        "nextAttemptAt", nextAttemptAt.toString()));
    }

    /**
     * 队列态停机（4xx 不可重试，或重试耗尽）：版本进入 {@code PUBLISH_FAILED}，
     * 脱敏原因由任务行的 {@code last_error_code} 持有；审核结论不回滚；审计 {@code PLUGIN_PUBLISH_FAILED}。
     */
    @Transactional
    public void markQueuedVersionFailed(Long versionId, String sanitizedErrorCode) {
        PluginVersion version = requireVersion(versionId);
        version.failPublication();
        versions.save(version);
        recordVersion(version.getCreatedBy(), "PLUGIN_PUBLISH_FAILED", versionId,
                Map.of("version", version.getVersion(),
                        "errorCode", sanitizedErrorCode,
                        "retryable", false));
    }

    private PluginVersion requireVersion(Long versionId) {
        return versions.findById(versionId)
                .orElseThrow(() -> new IllegalStateException("plugin version not found: " + versionId));
    }

    private PluginVersion requireScanVersion(Long versionId) {
        return versions.findByIdForUpdate(versionId)
                .orElseThrow(() -> new IllegalStateException("plugin version not found: " + versionId));
    }

    /**
     * 把上一已上架版本的展示覆盖值继承进本次快照。
     *
     * <p>与技能侧 {@code SkillPublishService} 的版本继承分支同一规则，判定本身在
     * {@link PluginMetadata#inheritPresentationFrom}；这里只负责取来源版本与读写快照。
     * 插件没有"提交时填写展示信息"的入口，因此不需要额外判断本次是否显式传值。
     *
     * <p>继承落在扫描完成、快照首次写库的这一刻：这是 {@code parsed_metadata_json} 的唯一写入点，
     * 换到别的层会让同一份元数据被写两次。
     */
    /** Freezes the parsed metadata snapshot, inheriting presentation from the previous release. */
    @Transactional
    public PluginVersion freezeMetadataSnapshot(PluginVersion version, String parsedMetadataJson) {
        version.setParsedMetadataJson(snapshotWithInheritedPresentation(version, parsedMetadataJson));
        return versions.save(version);
    }

    private String snapshotWithInheritedPresentation(PluginVersion version, String parsedMetadataJson) {
        PluginMetadata parsed = PluginMetadataJson.fromJson(parsedMetadataJson);
        if (parsed == null) {
            return parsedMetadataJson;
        }
        // 发布页填写的展示信息冻结在 source_payload 里，快照落库时才合并成 override：
        // 受理阶段还没有 parsed_metadata_json，直接写会被扫描结果覆盖。
        PluginMetadata metadata = applyPortalPresentation(parsed, version.getSourcePayload());
        PluginVersion previous = versions.findPublishedByPluginIdIn(List.of(version.getPluginId())).stream()
                .filter(candidate -> !candidate.getId().equals(version.getId()))
                .findFirst()
                .orElse(null);
        PluginMetadata inherited = metadata.inheritPresentationFrom(
                PluginMetadataJson.fromJson(previous == null ? null : previous.getParsedMetadataJson()),
                previous == null ? null : previous.getVersion());
        return inherited == parsed ? parsedMetadataJson : PluginMetadataJson.toJson(inherited);
    }

    /** 把 {@code source_payload.presentation} 叠加成 override；没填过就原样返回同一个实例。 */
    private PluginMetadata applyPortalPresentation(PluginMetadata metadata, Map<String, Object> payload) {
        Map<String, String> values = PluginSubmitPayload.presentation(payload);
        if (values.isEmpty()) {
            return metadata;
        }
        PluginMetadata result = metadata;
        String displayName = values.get("displayName");
        if (displayName != null) {
            result = result.withDisplayNameOverride(displayName);
        }
        String shortDescription = values.get("shortDescription");
        String overview = values.get("overview");
        if (shortDescription != null || overview != null) {
            result = result.withPresentation(shortDescription, overview,
                    PluginMetadata.PRESENTATION_SOURCE_PORTAL);
        }
        return result;
    }

    /**
     * 上架时把快照里的展示信息写回插件行。
     *
     * <p>与技能侧 {@code SkillPublishService} 的时机一致：<b>只有真正上架的那一刻</b>才覆盖
     * {@code plugin.display_name} / {@code summary}。待审或上架失败的版本不该改动市场里已有的标题。
     */
    private void applyListedPresentation(Plugin plugin, PluginVersion version) {
        PluginMetadata metadata = PluginMetadataJson.fromJson(version.getParsedMetadataJson());
        if (metadata == null) {
            return;
        }
        plugin.setDisplayName(metadata.displayName());
        plugin.setSummary(metadata.shortDescription());
    }

    /** 与技能侧 {@code SkillPublishService} 同一条判定：可见范围决定是否送审。 */
    public boolean requiresReview(Plugin plugin) {
        return PluginSubmitRouting.requiresReview(plugin.getVisibility());
    }

    public PluginSubmitRetryPolicy retryPolicy() {
        return retryPolicy;
    }

    private static void requireAvailablePackage(Plugin plugin, Long namespaceId) {
        Map<String, Object> detail = Map.of("packageName", plugin.getPackageName());
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("plugin.error.packageNameArchived", "PLUGIN_CONFLICT_PACKAGE_NAME_ARCHIVED", detail);
        }
        if (!plugin.getNamespaceId().equals(namespaceId)) {
            throw new DomainConflictException("plugin.error.packageNameTaken", "PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN", detail);
        }
    }

    private void markIndexDirty() {
        try {
            indexStates.findById((short) 1).ifPresent(state -> {
                state.markDirty(Instant.now(clock));
                indexStates.save(state);
            });
        } catch (RuntimeException e) {
            log.warn("Failed to mark the plugin index dirty: {}", e.getClass().getSimpleName());
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize scan report content", e);
        }
    }

    private void recordVersion(String actor, String action, Long versionId, Map<String, Object> detail) {
        auditLogService.record(actor, action, "PLUGIN_VERSION", versionId,
                requestIdAccessor.current(), null, null, toJson(detail));
    }

    /** 用户在界面上发起的动作带客户端上下文，便于事后区分「谁在什么时候点的重试」。 */
    private void recordVersion(String actor, String action, Long versionId, Map<String, Object> detail,
                               com.scb.dshhub.service.AuditRequestContext context) {
        auditLogService.record(actor, action, "PLUGIN_VERSION", versionId,
                requestIdAccessor.current(),
                context == null ? null : context.clientIp(),
                context == null ? null : context.userAgent(),
                toJson(detail));
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
