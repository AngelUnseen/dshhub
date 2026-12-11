package com.scb.dshhub.domain.plugin.service;


import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.event.PluginReviewSubmittedEvent;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginPublicationTask;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.review.ReviewTaskStatus;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.storage.ObjectStorageService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Handles governance-oriented mutations on plugins and versions, including
 * hiding, archiving, restoring, version withdrawal and destructive cleanup.
 *
 * <p>与技能侧 {@code SkillGovernanceService} 同构：状态迁移、权限判定与审计都在本层，
 * 应用层 {@code PluginLifecycleAppService} 只负责「按 namespace/slug（或 pluginId）取聚合 → 委派」。
 * 平台治理动作（隐藏 / 恢复）的 {@code SUPER_ADMIN} 角色闸门与技能侧一致，
 * 只在 {@code AdminPluginController} 的 {@code @PreAuthorize} 上判定。
 */
@Service
public class PluginGovernanceService {
    private static final Logger log = LoggerFactory.getLogger(PluginGovernanceService.class);

    private final PluginRepository pluginRepository;
    private final PluginVersionRepository pluginVersionRepository;
    private final PluginFileRepository pluginFileRepository;
    private final PluginPublicationTaskRepository publicationTasks;
    private final PluginScanReportRepository pluginScanReportRepository;
    private final PluginScanWaiverRepository pluginScanWaiverRepository;
    private final ReviewTaskRepository reviewTaskRepository;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectStorageService objectStorageService;

    public PluginGovernanceService(PluginRepository pluginRepository,
                                   PluginVersionRepository pluginVersionRepository,
                                   PluginFileRepository pluginFileRepository,
                                   PluginPublicationTaskRepository publicationTasks,
                                   PluginScanReportRepository pluginScanReportRepository,
                                   PluginScanWaiverRepository pluginScanWaiverRepository,
                                   ReviewTaskRepository reviewTaskRepository,
                                   AuditLogService auditLogService,
                                   ApplicationEventPublisher eventPublisher,
                                   ObjectStorageService objectStorageService) {
        this.pluginRepository = pluginRepository;
        this.pluginVersionRepository = pluginVersionRepository;
        this.pluginFileRepository = pluginFileRepository;
        this.publicationTasks = publicationTasks;
        this.pluginScanReportRepository = pluginScanReportRepository;
        this.pluginScanWaiverRepository = pluginScanWaiverRepository;
        this.reviewTaskRepository = reviewTaskRepository;
        this.auditLogService = auditLogService;
        this.eventPublisher = eventPublisher;
        this.objectStorageService = objectStorageService;
    }

    /**
     * 归档：唯一终态，禁止新版本与分发，包名继续占用；重复归档是幂等的空操作。
     */
    @Transactional
    public Plugin archivePlugin(Plugin plugin,
                                String actorUserId,
                                Map<Long, NamespaceRole> userNamespaceRoles,
                                String clientIp,
                                String userAgent,
                                String requestId,
                                String reason) {
        assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles);
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            return plugin;
        }
        plugin.archive(actorUserId);
        auditLogService.record(actorUserId, "ARCHIVE_PLUGIN", "PLUGIN", plugin.getId(), requestId,
                clientIp, userAgent, affectedVersions(plugin).put("reason", reason).build());
        return plugin;
    }

    /**
     * 取消归档：只回到 {@code ACTIVE}，刻意不自动解除隐藏（误点取消归档不能把内容推回市场）。
     */
    @Transactional
    public Plugin unarchivePlugin(Plugin plugin,
                                  String actorUserId,
                                  Map<Long, NamespaceRole> userNamespaceRoles,
                                  String clientIp,
                                  String userAgent,
                                  String requestId) {
        assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles);
        if (plugin.getStatus() != PluginStatus.ARCHIVED) {
            return plugin;
        }
        plugin.unarchive(actorUserId);
        auditLogService.record(actorUserId, "UNARCHIVE_PLUGIN", "PLUGIN", plugin.getId(), requestId,
                clientIp, userAgent, AuditDetail.builder().put("hidden", plugin.isHidden()).build());
        return plugin;
    }

    /**
     * 删除版本：只允许未公开发布的版本；删除前先解除扫描报告对它的外键引用。
     */
    @Transactional
    public void deleteVersion(Plugin plugin,
                              PluginVersion version,
                              String actorUserId,
                              Map<Long, NamespaceRole> userNamespaceRoles,
                              String clientIp,
                              String userAgent,
                              String requestId) {
        assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles);
        if (version.getStatus() != PluginVersionStatus.UPLOADED
                && version.getStatus() != PluginVersionStatus.REJECTED) {
            throw new DomainBadRequestException("plugin.error.versionDeleteUnsupported", version.getVersion());
        }
        if (pluginVersionRepository.findByPluginId(plugin.getId()).size() <= 1) {
            throw new DomainBadRequestException("plugin.error.versionDeleteLastVersion", version.getVersion());
        }
        purgeVersionArtifacts(plugin, version);
        auditLogService.record(actorUserId, "DELETE_PLUGIN_VERSION", "PLUGIN_VERSION", version.getId(), requestId,
                clientIp, userAgent, AuditDetail.of("version", version.getVersion()));
    }

    /**
     * 与技能侧 {@code SkillPublishService#REPLACEABLE_VERSION_STATUSES} 逐字一致的四个状态。
     *
     * <p>技能侧的含义是「已上传/已产生扫描结论但从未对外发布过」，这些版本的坐标可以原地重用来承载
     * 一次新提交。插件侧多出的 {@code PENDING_REVIEW} / {@code PUBLISHING} / {@code PUBLISH_FAILED}
     * 刻意不在集合内：前者的待审任务由受理链路先撤回（{@code withdrawPendingVersions}）再落到
     * {@code UPLOADED}，后两者已经有制品在路上或已进过私服；{@code PUBLISHED} / {@code YANKED}
     * 则是对外存在过的坐标，绝不允许被顶替。
     */
    private static final Set<PluginVersionStatus> REPLACEABLE_VERSION_STATUSES = Set.of(
            PluginVersionStatus.DRAFT,
            PluginVersionStatus.SCAN_FAILED,
            PluginVersionStatus.UPLOADED,
            PluginVersionStatus.REJECTED);

    /** 与技能侧同名判据：该状态下的同名版本可以被新提交替换，而不是抛版本冲突。 */
    public static boolean isReplaceableAtPublish(PluginVersionStatus status) {
        return REPLACEABLE_VERSION_STATUSES.contains(status);
    }

    /**
     * 与技能侧 {@code SkillPublishService#deleteReplaceableVersionArtifacts} 同名同义：
     * 受理新版本前，把占用同一坐标的历史版本及其制品清掉，让 {@code name@version} 可以重新写入。
     *
     * <p>与 {@link #deleteVersion} 的两处区别都是有意的：
     * <ul>
     *   <li>不做「最后一个版本」限制——替换场景下旧版本被删后紧接着就建新版本，
     *       按删除语义拦住会让「重传同名未发布版本」永远失败；</li>
     *   <li>不重复判定生命周期权限——调用方 {@code PluginPublishAppService} 已在受理入口
     *       校验过空间写权限，此处再查一次需要额外传入角色集合而无新信息。</li>
     * </ul>
     */
    @Transactional
    public void replaceUnpublishedVersion(Plugin plugin,
                                          PluginVersion version,
                                          String actorUserId,
                                          String requestId) {
        if (!isReplaceableAtPublish(version.getStatus())) {
            // 防御性兜底：调用方本应先判定并给出带 existingStatus 的 409，走到这里说明判定与删除脱节。
            throw new DomainConflictException("plugin.error.bumpVersion", "PLUGIN_CONFLICT_BUMP_VERSION",
                    Map.of("version", version.getVersion(), "existingStatus", version.getStatus().name()));
        }
        purgeVersionArtifacts(plugin, version);
        // 删除制品属治理动作，AGENTS.md 要求发布/删除链路保留审计。技能侧靠受理事件留痕，
        // 插件侧另有独立删除动作，故单独记一条，便于事后回答「这个坐标的旧包去哪了」。
        auditLogService.record(actorUserId, "PLUGIN_VERSION_REPLACED", "PLUGIN_VERSION", version.getId(),
                requestId, null, null, AuditDetail.of("version", version.getVersion()));
    }

    /**
     * 版本行与其制品的物理清理：解除扫描报告外键、解开 latest 指针、删暂存包与版本行。
     *
     * <p>{@code plugin_publication_task} 由 {@code ON DELETE CASCADE} 带走，不在此显式删除，
     * 与既有删除路径一致。
     */
    private void purgeVersionArtifacts(Plugin plugin, PluginVersion version) {
        reviewTaskRepository.deleteBySubjectTypeAndSubjectVersionId(ReviewSubjectType.PLUGIN_VERSION, version.getId());
        // fk_plugin_version_scan_report 阻止先删报告：先断开版本的报告指针，再删报告行。
        version.detachScanReport();
        pluginVersionRepository.save(version);
        pluginVersionRepository.flush();
        pluginScanReportRepository.detachVersion(version.getId());
        // FK 约束阻止删除版本行：latest_version_id 还指向它时，必须先解开引用并 flush。
        if (version.getId().equals(plugin.getLatestVersionId())) {
            PluginVersion latest = listed(plugin).stream().findFirst().orElse(null);
            if (latest == null) {
                plugin.clearLatestVersion();
            } else {
                plugin.pointToLatestVersion(latest.getId());
            }
            pluginRepository.save(plugin);
            pluginRepository.flush();
        }
        // 整包与逐文件对象两批键；行必须先删（plugin_file 有指向版本的外键）。
        List<String> storageKeys = new java.util.ArrayList<>();
        if (version.getTarballKey() != null) {
            storageKeys.add(version.getTarballKey());
        }
        pluginFileRepository.findByVersionId(version.getId())
                .forEach(file -> storageKeys.add(file.getStorageKey()));
        pluginFileRepository.deleteByVersionId(version.getId());
        deleteStorageAfterCommit(storageKeys);
        pluginVersionRepository.delete(version);
    }

    /**
     * 撤下已发布版本：{@code PUBLISHED -> YANKED}。容器状态、其余版本与包名占用都不变。
     */
    @Transactional
    public PluginVersion yankVersion(Plugin plugin,
                                     PluginVersion version,
                                     String actorUserId,
                                     Map<Long, NamespaceRole> userNamespaceRoles,
                                     String clientIp,
                                     String userAgent,
                                     String requestId,
                                     String reason) {
        assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles);
        return yankVersionInternal(plugin, version, actorUserId, clientIp, userAgent, requestId, reason);
    }

    /**
     * 撤版（平台治理）：按版本 ID 寻址，用悲观锁串行化同一版本；角色闸门只在
     * {@code AdminPluginController} 的 {@code @PreAuthorize} 上判定，与技能侧同口径。
     */
    @Transactional
    public PluginVersion yankVersionAsAdmin(Long versionId,
                                            String actorUserId,
                                            String clientIp,
                                            String userAgent,
                                            String requestId,
                                            String reason) {
        PluginVersion version = pluginVersionRepository.findByIdForUpdate(versionId)
                .orElseThrow(() -> new DomainNotFoundException("error.plugin.version.notFound", versionId));
        Plugin plugin = pluginRepository.findById(version.getPluginId())
                .orElseThrow(() -> new DomainNotFoundException("error.plugin.notFound", version.getPluginId()));
        return yankVersionInternal(plugin, version, actorUserId, clientIp, userAgent, requestId, reason);
    }

    private PluginVersion yankVersionInternal(Plugin plugin,
                                             PluginVersion version,
                                             String actorUserId,
                                             String clientIp,
                                             String userAgent,
                                             String requestId,
                                             String reason) {
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", plugin.getStatus());
        }
        if (version.getStatus() != PluginVersionStatus.PUBLISHED) {
            throw new DomainConflictException("plugin.error.versionNotYankable", "PLUGIN_CONFLICT_VERSION_NOT_YANKABLE", Map.of("version", version.getVersion(), "status", version.getStatus(),
                            "allowedFrom", List.of(PluginVersionStatus.PUBLISHED)));
        }
        version.yank(actorUserId);
        List<PluginVersion> remaining = listed(plugin);
        if (remaining.isEmpty()) {
            plugin.clearLatestVersion();
        } else {
            plugin.pointToLatestVersion(remaining.getFirst().getId());
        }
        auditLogService.record(actorUserId, "YANK_PLUGIN_VERSION", "PLUGIN_VERSION", version.getId(), requestId,
                clientIp, userAgent,
                AuditDetail.builder().put("reason", reason).put("noInstallableVersions", remaining.isEmpty()).build());
        return version;
    }

    /**
     * 撤回审核：只有提交人本人可以撤回待审版本，撤回后版本回到扫描通过、提交单置为取消。
     */
    @Transactional
    public PluginVersion withdrawReview(Plugin plugin,
                                        PluginVersion version,
                                        String actorUserId,
                                        String clientIp,
                                        String userAgent,
                                        String requestId) {
        if (version.getStatus() != PluginVersionStatus.PENDING_REVIEW) {
            throw new DomainBadRequestException("review.withdraw.not_pending", version.getId());
        }
        ReviewTask task = reviewTaskRepository.findBySubjectTypeAndSubjectVersionIdAndStatus(
                        ReviewSubjectType.PLUGIN_VERSION, version.getId(), ReviewTaskStatus.PENDING)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found_for_version", version.getId()));
        if (!task.getSubmittedBy().equals(actorUserId)) {
            throw new DomainForbiddenException("review.withdraw.not_submitter");
        }
        reviewTaskRepository.delete(task);
        version.withdrawReview();
        pluginVersionRepository.save(version);
        auditLogService.record(actorUserId, "REVIEW_WITHDRAW", "PLUGIN_VERSION", version.getId(), requestId,
                clientIp, userAgent, AuditDetail.of("version", version.getVersion()));
        return version;
    }

    /**
     * 提交版本审核：与技能侧 {@code SkillReviewSubmitService#submitForReview} 同义。
     *
     * <p>提审同时声明目标可见范围：请求值写在版本上，审核通过时由
     * {@code PluginReviewDecisionService} 写回容器。版本必须已扫描通过
     * （{@code UPLOADED}）——插件的 {@code DRAFT} 表示尚未扫描，与技能侧的历史
     * {@code DRAFT} 不是同一件事，因此不允许从这里跳入审核队列。
     */
    @Transactional
    public PluginVersion submitForReview(Plugin plugin,
                                         PluginVersion version,
                                         PluginVisibility targetVisibility,
                                         String actorUserId,
                                         Map<Long, NamespaceRole> userNamespaceRoles,
                                         Set<String> platformRoles,
                                         String clientIp,
                                         String userAgent,
                                         String requestId) {
        assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles, platformRoles);
        assertNoPendingVisibility(plugin.getId());
        if (version.getStatus() != PluginVersionStatus.UPLOADED) {
            throw new DomainBadRequestException("plugin.error.versionSubmitNotScanned", version.getVersion());
        }
        if (!version.getPluginId().equals(plugin.getId())) {
            throw new DomainBadRequestException("error.plugin.version.mismatch");
        }
        version.setRequestedVisibility(targetVisibility);
        version.markAwaitingReview();
        pluginVersionRepository.save(version);
        ReviewTask task = reviewTaskRepository.save(ReviewTask.forPluginVersion(version.getId(), plugin.getId(),
                plugin.getNamespaceId(), version.getVersion(), version.getCreatedBy()));
        eventPublisher.publishEvent(new PluginReviewSubmittedEvent(task.getId(), plugin.getNamespaceId(),
                plugin.getPackageName(), version.getVersion(), Instant.now()));
        auditLogService.record(actorUserId, "SUBMIT_REVIEW", "PLUGIN_VERSION", version.getId(), requestId,
                clientIp, userAgent, AuditDetail.builder()
                        .put("version", version.getVersion())
                        .put("targetVisibility", targetVisibility == null ? null : targetVisibility.name())
                        .build());
        return version;
    }

    /**
     * 确认版本发布：与技能侧 {@code SkillReviewSubmitService#confirmPublish} 同义。
     *
     * <p>{@code PRIVATE} 版本无需审核，扫描通过后停在 {@code UPLOADED}；作者显式确认后
     * 才真正上架一次。上传型来源（zip/folder/git）先进内部代发队列，npm 来源本来就在源上，
     * 直接落 {@code PUBLISHED} 并前移指针。这与「重试失败代发」是两件事，后者走
     * {@code PluginPublishRetryService}。
     */
    @Transactional
    public PluginVersion confirmPublish(Plugin plugin,
                                        PluginVersion version,
                                        String actorUserId,
                                        Map<Long, NamespaceRole> userNamespaceRoles,
                                        Set<String> platformRoles,
                                        Set<String> tokenCapabilities,
                                        String clientIp,
                                        String userAgent,
                                        String requestId) {
        PluginTokenCapabilityPolicy.require(tokenCapabilities, PluginTokenCapabilityPolicy.PUBLISH_PRIVATE);
        assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles, platformRoles);
        assertNoPendingVisibility(plugin.getId());
        if (plugin.getVisibility() != PluginVisibility.PRIVATE) {
            throw new DomainBadRequestException("plugin.error.confirmNotPrivate");
        }
        if (version.getStatus() != PluginVersionStatus.UPLOADED) {
            throw new DomainBadRequestException("plugin.error.versionConfirmNotUploaded", version.getVersion());
        }
        if (!version.getPluginId().equals(plugin.getId())) {
            throw new DomainBadRequestException("error.plugin.version.mismatch");
        }
        Instant now = Instant.now();
        if (version.getSubmissionSource().requiresPublication()) {
            version.queueInternalPublication();
            pluginVersionRepository.save(version);
            publicationTasks.save(new PluginPublicationTask(version.getId(), now));
        } else {
            version.markPublished(now);
            plugin.pointToLatestVersion(version.getId());
            pluginRepository.save(plugin);
            pluginVersionRepository.save(version);
        }
        auditLogService.record(actorUserId, "CONFIRM_PUBLISH", "PLUGIN_VERSION", version.getId(), requestId,
                clientIp, userAgent, AuditDetail.of("version", version.getVersion()));
        return version;
    }

    /** 与技能侧 {@code SkillVisibilityService#assertNoPendingVisibility} 同名同义。 */
    private void assertNoPendingVisibility(Long pluginId) {
        if (reviewTaskRepository.existsBySubjectIdAndPluginRequestedVisibilityIsNotNullAndStatus(
                pluginId, ReviewTaskStatus.PENDING)) {
            throw new DomainConflictException("plugin.visibility.pending");
        }
    }

    /**
     * 隐藏（下架）：写 hidden 三列与 updatedBy，不迁移 status、不改 latest 指针。平台治理动作。
     *
     * <p>平台角色闸门与技能侧 {@code SkillGovernanceService.hideSkill} 同口径：只在
     * {@code AdminPluginController} 的 {@code @PreAuthorize} 上判定一次，本层不再二次断言。
     */
    @Transactional
    public Plugin hidePlugin(Plugin plugin,
                             String actorUserId,
                             String clientIp,
                             String userAgent,
                             String requestId,
                             String reason) {
        plugin.hide(actorUserId);
        auditLogService.record(actorUserId, "HIDE_PLUGIN", "PLUGIN", plugin.getId(), requestId,
                clientIp, userAgent, AuditDetail.builder().put("reason", reason).build());
        return plugin;
    }

    /**
     * 恢复上架：只清隐藏标记。恢复不是重新发布——不重算 latest 指针、不重校验扫描裁决；
     * 可见性仍由归档状态、可见范围与空间公开状态决定。
     */
    @Transactional
    public Plugin unhidePlugin(Plugin plugin,
                               String actorUserId,
                               String clientIp,
                               String userAgent,
                               String requestId) {
        plugin.show(actorUserId);
        auditLogService.record(actorUserId, "UNHIDE_PLUGIN", "PLUGIN", plugin.getId(), requestId,
                clientIp, userAgent, null);
        return plugin;
    }

    /**
     * 恢复 npm 来源版本前的扫描闸门：恢复前仍要求裁决可放行，供可见性变更复用。
     * 调用方都已有事务（{@code PluginVisibilityAppService}），这里不再单独开启。
     */
    public PluginScanReport requireAllowedReport(Plugin plugin, PluginVersion version) {
        PluginScanReport report = pluginScanReportRepository.findLatestSucceededByVersionId(version.getId())
                .orElseThrow(() -> new DomainConflictException("plugin.error.versionNotYankable"));
        if (report.getVerdict() == PluginScanVerdict.RED && (report.getFingerprint() == null
                || pluginScanWaiverRepository.findByFingerprint(
                        plugin.getPackageName(), version.getVersion(), report.getFingerprint())
                .filter(waiver -> waiver.isEffective()).isEmpty())) {
            throw new DomainConflictException("plugin.error.versionNotYankable");
        }
        return report;
    }

    /**
     * 生命周期动作的统一授权口径：所有者或空间 {@code ADMIN/OWNER}。
     * 重发流程在应用层组装制品，需要复用同一口径，故公开。
     */
    public void assertCanManageLifecycle(Plugin plugin,
                                         String actorUserId,
                                         Map<Long, NamespaceRole> userNamespaceRoles) {
        assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles, Set.of());
    }

    /** 与技能侧 {@code SkillReviewSubmitService#assertCanManageLifecycle} 同一条判定。 */
    public void assertCanManageLifecycle(Plugin plugin,
                                         String actorUserId,
                                         Map<Long, NamespaceRole> userNamespaceRoles,
                                         Set<String> platformRoles) {
        NamespaceRole namespaceRole = userNamespaceRoles != null
                ? userNamespaceRoles.get(plugin.getNamespaceId()) : null;
        boolean canManage = plugin.getOwnerId().equals(actorUserId)
                || namespaceRole == NamespaceRole.ADMIN
                || namespaceRole == NamespaceRole.OWNER
                || (platformRoles != null && platformRoles.contains("SUPER_ADMIN"));
        if (!canManage) {
            throw new DomainForbiddenException("plugin.error.noPermission", "PLUGIN_AUTH_NO_PERMISSION", Map.of());
        }
    }

    private void deleteStorageAfterCommit(List<String> storageKeys) {
        List<String> keys = storageKeys.stream()
                .filter(key -> key != null && !key.isBlank()).distinct().toList();
        if (keys.isEmpty()) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteStorage(keys);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteStorage(keys);
            }
        });
    }

    private void deleteStorage(List<String> keys) {
        try {
            objectStorageService.deleteObjects(keys);
        } catch (RuntimeException e) {
            log.warn("Failed to delete plugin storage after commit: keyCount={}", keys.size(), e);
        }
    }

    private List<PluginVersion> listed(Plugin plugin) {
        return pluginVersionRepository.findPublishedByPluginIdIn(List.of(plugin.getId()));
    }

    private AuditDetail.Builder affectedVersions(Plugin plugin) {
        return AuditDetail.builder().put("affectedVersions",
                pluginVersionRepository.findByPluginId(plugin.getId()).stream()
                        .map(PluginVersion::getVersion).toList());
    }
}
