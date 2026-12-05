package com.scb.dshhub.domain.plugin.service;

import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.event.PluginReviewSubmittedEvent;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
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
 * 应用层 {@code PluginLifecycleAppService} 只负责「按 namespace/slug 取聚合 → 委派 → 组装响应」。
 * 平台治理动作（隐藏 / 恢复 / 转移归属人）的 {@code SUPER_ADMIN} 角色闸门仍在
 * {@code AdminPluginController} 的 {@code @PreAuthorize} 上，这里保留服务内二次校验。
 */
@Service
public class PluginGovernanceService {
    private static final Logger log = LoggerFactory.getLogger(PluginGovernanceService.class);

    private final PluginRepository pluginRepository;
    private final PluginVersionRepository pluginVersionRepository;
    private final PluginSubmitRepository pluginSubmitRepository;
    private final PluginScanReportRepository pluginScanReportRepository;
    private final PluginScanWaiverRepository pluginScanWaiverRepository;
    private final ReviewTaskRepository reviewTaskRepository;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectStorageService objectStorageService;

    public PluginGovernanceService(PluginRepository pluginRepository,
                                   PluginVersionRepository pluginVersionRepository,
                                   PluginSubmitRepository pluginSubmitRepository,
                                   PluginScanReportRepository pluginScanReportRepository,
                                   PluginScanWaiverRepository pluginScanWaiverRepository,
                                   ReviewTaskRepository reviewTaskRepository,
                                   AuditLogService auditLogService,
                                   ApplicationEventPublisher eventPublisher,
                                   ObjectStorageService objectStorageService) {
        this.pluginRepository = pluginRepository;
        this.pluginVersionRepository = pluginVersionRepository;
        this.pluginSubmitRepository = pluginSubmitRepository;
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
        auditLogService.record(actorUserId, "PLUGIN_ARCHIVED", "PLUGIN", plugin.getId(), requestId,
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
        auditLogService.record(actorUserId, "PLUGIN_UNARCHIVED", "PLUGIN", plugin.getId(), requestId,
                clientIp, userAgent, AuditDetail.builder().put("hidden", plugin.isHidden()).build());
        return plugin;
    }

    /**
     * 删除版本：只允许未公开发布的版本；删除前先解除提交单与扫描报告对它的外键引用。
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
        if (version.getStatus() != PluginVersionStatus.SCAN_PASSED
                && version.getStatus() != PluginVersionStatus.REJECTED) {
            throw new DomainBadRequestException("plugin.error.versionDeleteUnsupported", version.getVersion());
        }
        if (pluginVersionRepository.findByPluginId(plugin.getId()).size() <= 1) {
            throw new DomainBadRequestException("plugin.error.versionDeleteLastVersion", version.getVersion());
        }
        reviewTaskRepository.deleteBySubjectTypeAndSubjectVersionId(ReviewSubjectType.PLUGIN_VERSION, version.getId());
        pluginSubmitRepository.detachVersion(version.getId());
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
        deleteStorageAfterCommit(version.getTarballKey() == null
                ? List.of() : List.of(version.getTarballKey()));
        pluginVersionRepository.delete(version);
        auditLogService.record(actorUserId, "DELETE_PLUGIN_VERSION", "PLUGIN_VERSION", version.getId(), requestId,
                clientIp, userAgent, AuditDetail.of("version", version.getVersion()));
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
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", plugin.getStatus());
        }
        if (version.getStatus() != PluginVersionStatus.PUBLISHED) {
            throw new PluginApiException("PLUGIN_CONFLICT_VERSION_NOT_YANKABLE", "plugin.error.versionNotYankable",
                    Map.of("version", version.getVersion(), "status", version.getStatus(),
                            "allowedFrom", List.of(PluginVersionStatus.PUBLISHED)));
        }
        version.yank(actorUserId);
        List<PluginVersion> remaining = listed(plugin);
        if (remaining.isEmpty()) {
            plugin.clearLatestVersion();
        } else {
            plugin.pointToLatestVersion(remaining.getFirst().getId());
        }
        auditLogService.record(actorUserId, "PLUGIN_VERSION_YANKED", "PLUGIN_VERSION", version.getId(), requestId,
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
        PluginSubmit submission = pluginSubmitRepository.findByPluginVersionId(version.getId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found_for_version", version.getId()));
        reviewTaskRepository.delete(task);
        version.withdrawReview();
        pluginVersionRepository.save(version);
        submission.toCanceled("REVIEW_WITHDRAWN");
        pluginSubmitRepository.save(submission);
        auditLogService.record(actorUserId, "REVIEW_WITHDRAW", "PLUGIN_VERSION", version.getId(), requestId,
                clientIp, userAgent, AuditDetail.of("version", version.getVersion()));
        return version;
    }

    /**
     * 提交版本审核：把撤回后停在 {@code SCAN_PASSED} 的版本重新送审，沿用同一条提交记录。
     */
    @Transactional
    public PluginVersion submitForReview(Plugin plugin,
                                         PluginVersion version,
                                         String actorUserId,
                                         Map<Long, NamespaceRole> userNamespaceRoles,
                                         String clientIp,
                                         String userAgent,
                                         String requestId) {
        assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles);
        if (version.getStatus() != PluginVersionStatus.SCAN_PASSED) {
            throw new DomainBadRequestException("plugin.error.versionSubmitNotScanned", version.getVersion());
        }
        PluginSubmit submission = pluginSubmitRepository.findByPluginVersionId(version.getId())
                .orElseThrow(() -> new DomainBadRequestException(
                        "plugin.error.versionSubmitNotScanned", version.getVersion()));
        submission.reopenForReview();
        pluginSubmitRepository.save(submission);
        version.markAwaitingReview();
        pluginVersionRepository.save(version);
        ReviewTask task = reviewTaskRepository.save(ReviewTask.forPluginVersion(version.getId(), plugin.getId(),
                plugin.getNamespaceId(), version.getVersion(), submission.getSubmittedBy()));
        eventPublisher.publishEvent(new PluginReviewSubmittedEvent(task.getId(), plugin.getNamespaceId(),
                plugin.getPackageName(), version.getVersion(), Instant.now()));
        auditLogService.record(actorUserId, "SUBMIT_REVIEW", "PLUGIN_VERSION", version.getId(), requestId,
                clientIp, userAgent, AuditDetail.of("version", version.getVersion()));
        return version;
    }

    /**
     * 确认版本发布：私有插件无需审核，把扫描通过的版本立即送入代发队列。
     */
    @Transactional
    public PluginVersion confirmPublish(Plugin plugin,
                                        PluginVersion version,
                                        String actorUserId,
                                        Map<Long, NamespaceRole> userNamespaceRoles,
                                        String clientIp,
                                        String userAgent,
                                        String requestId) {
        assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles);
        if (plugin.getVisibility() != PluginVisibility.PRIVATE) {
            throw new DomainBadRequestException("plugin.error.confirmNotPrivate");
        }
        if (version.getStatus() != PluginVersionStatus.APPROVED
                && version.getStatus() != PluginVersionStatus.SCAN_PASSED) {
            throw new DomainBadRequestException("plugin.error.versionConfirmNotUploaded", version.getVersion());
        }
        if (!version.getSubmissionSource().requiresPublication()) {
            throw new PluginApiException("PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE", "plugin.error.publishNotRetryable");
        }
        version.queuePublishRetry(actorUserId);
        pluginVersionRepository.save(version);
        auditLogService.record(actorUserId, "CONFIRM_PUBLISH", "PLUGIN_VERSION", version.getId(), requestId,
                clientIp, userAgent, AuditDetail.of("version", version.getVersion()));
        return version;
    }

    /**
     * 可治理版本列表：已发布或已撤下的版本，权限与生命周期动作同口径。
     */
    @Transactional(readOnly = true)
    public List<PluginVersion> governableVersions(Plugin plugin,
                                                  String actorUserId,
                                                  Map<Long, NamespaceRole> userNamespaceRoles) {
        assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles);
        return pluginVersionRepository.findByPluginId(plugin.getId()).stream()
                .filter(version -> version.getStatus() == PluginVersionStatus.PUBLISHED
                        || version.getStatus() == PluginVersionStatus.YANKED)
                .toList();
    }

    /**
     * 隐藏（下架）：只写 hidden 三列，不迁移 status、不改 latest 指针。平台治理动作。
     */
    @Transactional
    public Plugin hidePlugin(Plugin plugin,
                             String actorUserId,
                             Set<String> platformRoles,
                             String clientIp,
                             String userAgent,
                             String requestId,
                             String reason) {
        assertPlatformAdmin(platformRoles);
        plugin.hide(actorUserId);
        auditLogService.record(actorUserId, "PLUGIN_HIDDEN", "PLUGIN", plugin.getId(), requestId,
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
                               Set<String> platformRoles,
                               String clientIp,
                               String userAgent,
                               String requestId) {
        assertPlatformAdmin(platformRoles);
        plugin.show();
        auditLogService.record(actorUserId, "PLUGIN_RESTORED", "PLUGIN", plugin.getId(), requestId,
                clientIp, userAgent, null);
        return plugin;
    }

    /**
     * 转移归属人：只改 owner_id，created_by 保留创建人。平台治理动作。
     */
    @Transactional
    public Plugin transferOwner(Plugin plugin,
                                String newOwnerId,
                                String actorUserId,
                                Set<String> platformRoles,
                                String clientIp,
                                String userAgent,
                                String requestId) {
        assertPlatformAdmin(platformRoles);
        if (newOwnerId == null || newOwnerId.isBlank()) {
            throw new DomainBadRequestException("plugin.error.invalidOwner");
        }
        String previousOwnerId = plugin.getOwnerId();
        plugin.transferOwner(newOwnerId.trim());
        auditLogService.record(actorUserId, "PLUGIN_OWNER_TRANSFERRED", "PLUGIN", plugin.getId(), requestId,
                clientIp, userAgent, AuditDetail.builder().put("previousOwnerId", previousOwnerId)
                        .put("ownerId", newOwnerId.trim()).build());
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
        NamespaceRole namespaceRole = userNamespaceRoles != null
                ? userNamespaceRoles.get(plugin.getNamespaceId()) : null;
        boolean canManage = plugin.getOwnerId().equals(actorUserId)
                || namespaceRole == NamespaceRole.ADMIN
                || namespaceRole == NamespaceRole.OWNER;
        if (!canManage) {
            throw new PluginApiException("PLUGIN_AUTH_NO_PERMISSION", "plugin.error.noPermission");
        }
    }

    private void assertPlatformAdmin(Set<String> platformRoles) {
        if (platformRoles == null || !platformRoles.contains("SUPER_ADMIN")) {
            throw new PluginApiException("PLUGIN_AUTH_NO_PERMISSION", "plugin.error.noPermission");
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
