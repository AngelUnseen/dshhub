package com.scb.dshhub.service.plugin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.PluginSubmitStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.review.ReviewTaskStatus;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.dto.PluginLifecycleMutationResponse;
import com.scb.dshhub.dto.PluginVersionRereleaseRequest;
import com.scb.dshhub.dto.PluginVersionYankRequest;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.PackageArchive;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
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
 * Orchestrates plugin lifecycle mutations so controllers only handle transport
 * concerns and envelope assembly.
 *
 * <p>授权口径与技能侧 {@code SkillLifecycleAppService} / {@code SkillGovernanceService} 对齐：
 * <ul>
 *   <li>归档 / 取消归档 / 撤版 / 删除版本 / 重新发布 / 提审 / 确认发布 / 列出可治理版本：
 *       所有者或空间 ADMIN/OWNER；</li>
 *   <li>隐藏 / 恢复 / 转移归属人：平台治理权限（{@code SUPER_ADMIN}），空间管理员不参与。</li>
 * </ul>
 * 平台管理员不从 portal 入口参与判定：平台入口 {@code /api/v1/admin/plugins} 与技能侧
 * {@code /api/v1/admin/skills} 同构，由控制器上的 {@code @PreAuthorize} 先做角色闸门。
 */
@Service
public class PluginLifecycleAppService {
    private static final Logger log = LoggerFactory.getLogger(PluginLifecycleAppService.class);

    private final NamespaceRepository namespaces;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginSubmitRepository submissions;
    private final PluginScanReportRepository reports;
    private final PluginScanWaiverRepository waivers;
    private final ReviewTaskRepository reviewTasks;
    private final NpmRegistryPort registry;
    private final PluginIndexService index;
    private final AuditLogService audit;
    private final RequestIdAccessor requestId;
    private final ObjectStorageService objectStorage;
    private final TarGzPackageReader packageReader;
    private final NpmTarballNormalizer tarballNormalizer;
    private final ArchiveLimits archiveLimits;
    private final ApplicationEventPublisher events;
    private final ObjectMapper mapper;

    public PluginLifecycleAppService(NamespaceRepository namespaces, PluginRepository plugins,
                                     PluginVersionRepository versions, PluginSubmitRepository submissions,
                                     PluginScanReportRepository reports, PluginScanWaiverRepository waivers,
                                     ReviewTaskRepository reviewTasks, NpmRegistryPort registry,
                                     PluginIndexService index, AuditLogService audit, RequestIdAccessor requestId,
                                     ObjectStorageService objectStorage, TarGzPackageReader packageReader,
                                     NpmTarballNormalizer tarballNormalizer, ArchiveLimits archiveLimits,
                                     ApplicationEventPublisher events, ObjectMapper mapper) {
        this.namespaces = namespaces;
        this.plugins = plugins;
        this.versions = versions;
        this.submissions = submissions;
        this.reports = reports;
        this.waivers = waivers;
        this.reviewTasks = reviewTasks;
        this.registry = registry;
        this.index = index;
        this.audit = audit;
        this.requestId = requestId;
        this.objectStorage = objectStorage;
        this.packageReader = packageReader;
        this.tarballNormalizer = tarballNormalizer;
        this.archiveLimits = archiveLimits;
        this.events = events;
        this.mapper = mapper;
    }

    public record PluginGovernanceResult(PluginStatus status, boolean noInstallableVersions) {}

    public record PluginGovernableVersion(String version, PluginVersionStatus status) {}

    @Transactional
    public PluginGovernanceResult archivePlugin(String namespace,
                                                String slug,
                                                AdminPluginActionRequest request,
                                                String userId,
                                                Map<Long, NamespaceRole> userNamespaceRoles,
                                                AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        assertCanManageLifecycle(plugin, userId, userNamespaceRoles);
        boolean changed = plugin.getStatus() != PluginStatus.ARCHIVED;
        plugin.archive(userId);
        if (changed) {
            record(plugin, null, "PLUGIN_ARCHIVED", affectedVersions(plugin).put("reason", reason(request)),
                    userId, auditContext);
        }
        return new PluginGovernanceResult(plugin.getStatus(), !plugin.hasPublishedVersion());
    }

    @Transactional
    public PluginGovernanceResult unarchivePlugin(String namespace,
                                                  String slug,
                                                  AdminPluginActionRequest request,
                                                  String userId,
                                                  Map<Long, NamespaceRole> userNamespaceRoles,
                                                  AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        assertCanManageLifecycle(plugin, userId, userNamespaceRoles);
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            plugin.unarchive(userId);
            record(plugin, null, "PLUGIN_UNARCHIVED",
                    AuditDetail.builder().put("reason", reason(request)).put("hidden", plugin.isHidden()),
                    userId, auditContext);
        }
        return new PluginGovernanceResult(plugin.getStatus(), !plugin.hasPublishedVersion());
    }

    @Transactional
    public PluginLifecycleMutationResponse deleteVersion(String namespace,
                                                         String slug,
                                                         String version,
                                                         String userId,
                                                         Map<Long, NamespaceRole> userNamespaceRoles,
                                                         AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        assertCanManageLifecycle(plugin, userId, userNamespaceRoles);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        if (pluginVersion.getStatus() != PluginVersionStatus.SCAN_PASSED
                && pluginVersion.getStatus() != PluginVersionStatus.REJECTED) {
            throw new DomainBadRequestException("plugin.error.versionDeleteUnsupported", version);
        }
        if (versions.findByPluginId(plugin.getId()).size() <= 1) {
            throw new DomainBadRequestException("plugin.error.versionDeleteLastVersion", version);
        }
        reviewTasks.deleteBySubjectTypeAndSubjectVersionId(ReviewSubjectType.PLUGIN_VERSION, pluginVersion.getId());
        submissions.detachVersion(pluginVersion.getId());
        reports.detachVersion(pluginVersion.getId());
        if (pluginVersion.getId().equals(plugin.getLatestVersionId())) {
            PluginVersion latest = listed(plugin).stream().findFirst().orElse(null);
            if (latest == null) {
                plugin.clearLatestVersion();
            } else {
                plugin.pointToLatestVersion(latest.getId());
            }
            plugins.save(plugin);
            plugins.flush();
        }
        deleteStorageAfterCommit(pluginVersion.getTarballKey() == null
                ? List.of() : List.of(pluginVersion.getTarballKey()));
        versions.delete(pluginVersion);
        audit.record(userId, "DELETE_PLUGIN_VERSION", "PLUGIN_VERSION", pluginVersion.getId(),
                requestId.current(), auditContext.clientIp(), auditContext.userAgent(),
                AuditDetail.of("version", version));
        return new PluginLifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "DELETE_VERSION", version);
    }

    /**
     * 撤下已发布版本：{@code PUBLISHED -> YANKED}。容器状态、其余版本与包名占用都不变。
     * 请求里带 {@code action=UNYANK} 时改走恢复分支。
     */
    @Transactional
    public PluginGovernanceResult yankVersion(String namespace,
                                              String slug,
                                              String version,
                                              PluginVersionYankRequest request,
                                              String userId,
                                              Map<Long, NamespaceRole> userNamespaceRoles,
                                              AuditRequestContext auditContext) {
        boolean unyank = request != null && request.unyankRequested();
        String reason = request == null ? null : request.reason();
        return changeVersion(namespace, slug, version, unyank, reason, userId, userNamespaceRoles, auditContext);
    }

    @Transactional
    public PluginLifecycleMutationResponse withdrawReview(String namespace,
                                                          String slug,
                                                          String version,
                                                          String userId,
                                                          AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        if (pluginVersion.getStatus() != PluginVersionStatus.PENDING_REVIEW) {
            throw new DomainBadRequestException("review.withdraw.not_pending", pluginVersion.getId());
        }
        ReviewTask task = reviewTasks.findBySubjectTypeAndSubjectVersionIdAndStatus(
                        ReviewSubjectType.PLUGIN_VERSION, pluginVersion.getId(), ReviewTaskStatus.PENDING)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found_for_version", pluginVersion.getId()));
        if (!task.getSubmittedBy().equals(userId)) {
            throw new DomainForbiddenException("review.withdraw.not_submitter");
        }
        PluginSubmit submission = submissions.findByPluginVersionId(pluginVersion.getId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found_for_version", pluginVersion.getId()));
        reviewTasks.delete(task);
        pluginVersion.withdrawReview();
        versions.save(pluginVersion);
        submission.toCanceled("REVIEW_WITHDRAWN");
        submissions.save(submission);
        audit.record(userId, "REVIEW_WITHDRAW", "PLUGIN_VERSION", pluginVersion.getId(),
                requestId.current(), auditContext.clientIp(), auditContext.userAgent(),
                AuditDetail.of("version", version));
        return new PluginLifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "WITHDRAW_REVIEW",
                pluginVersion.getStatus().name());
    }

    /**
     * 重新发布版本：以已上架版本为模板，在保持内容不变的前提下用新版本号重新走一遍提交流程。
     */
    @Transactional
    public PluginLifecycleMutationResponse rereleaseVersion(String namespace,
                                                            String slug,
                                                            String version,
                                                            PluginVersionRereleaseRequest request,
                                                            String userId,
                                                            Map<Long, NamespaceRole> userNamespaceRoles,
                                                            AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        assertCanManageLifecycle(plugin, userId, userNamespaceRoles);
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", plugin.getStatus());
        }
        String targetVersion = request.targetVersion().trim();
        if (targetVersion.isEmpty()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        PluginVersion source = findVersion(plugin.getId(), version);
        if (source.getStatus() != PluginVersionStatus.PUBLISHED) {
            throw new DomainBadRequestException("plugin.error.versionNotPublished", version);
        }
        if (!source.getSubmissionSource().requiresPublication()) {
            throw new DomainBadRequestException("plugin.error.rereleaseUnsupportedSource",
                    source.getSourceType().dbValue());
        }
        if (targetVersion.equals(version)
                || versions.findByPluginIdAndVersion(plugin.getId(), targetVersion).isPresent()) {
            throw new DomainBadRequestException("plugin.error.versionExists", targetVersion);
        }
        if (submissions.findActiveByPackageNameAndVersion(plugin.getPackageName(), targetVersion).isPresent()) {
            throw new DomainConflictException("PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT");
        }
        byte[] repacked = repackForRerelease(source, targetVersion);
        PluginSubmit submission = new PluginSubmit(plugin.getNamespaceId(), userId,
                source.getSubmissionSource(), plugin.getPackageName(), targetVersion);
        submission.setSourcePayload(PluginSubmitPayload.archive(targetVersion + ".tgz", plugin.getVisibility()));
        PluginSubmit saved = submissions.save(submission);
        submissions.flush();
        String stagedKey = PluginMarketContract.stagingObjectKey(String.valueOf(saved.getId()));
        try (ByteArrayInputStream stream = new ByteArrayInputStream(repacked)) {
            objectStorage.putObject(stagedKey, stream, repacked.length, "application/gzip");
        } catch (IOException e) {
            throw new IllegalStateException("failed to stage the rereleased package", e);
        }
        saved.setStagedTarballKey(stagedKey);
        saved.setTarballSha512(NpmTarballNormalizer.sha512Hex(repacked));
        submissions.save(saved);
        audit.record(userId, "RERELEASE_PLUGIN_VERSION", "PLUGIN_VERSION", source.getId(),
                requestId.current(), auditContext.clientIp(), auditContext.userAgent(),
                AuditDetail.builder().put("sourceVersion", version).put("targetVersion", targetVersion)
                        .put("submissionId", saved.getId()).build());
        return new PluginLifecycleMutationResponse(plugin.getId(), null, "RERELEASE_VERSION",
                PluginSubmitStatus.RECEIVED.name());
    }

    /**
     * 提交版本审核：把撤回后停在 {@code SCAN_PASSED} 的版本重新送审，沿用同一条提交记录。
     */
    @Transactional
    public PluginLifecycleMutationResponse submitForReview(String namespace,
                                                           String slug,
                                                           String version,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNamespaceRoles,
                                                           AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        assertCanManageLifecycle(plugin, userId, userNamespaceRoles);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        if (pluginVersion.getStatus() != PluginVersionStatus.SCAN_PASSED) {
            throw new DomainBadRequestException("plugin.error.versionSubmitNotScanned", version);
        }
        PluginSubmit submission = submissions.findByPluginVersionId(pluginVersion.getId())
                .orElseThrow(() -> new DomainBadRequestException("plugin.error.versionSubmitNotScanned", version));
        submission.reopenForReview();
        submissions.save(submission);
        pluginVersion.markAwaitingReview();
        versions.save(pluginVersion);
        ReviewTask task = reviewTasks.save(ReviewTask.forPluginVersion(pluginVersion.getId(), plugin.getId(),
                plugin.getNamespaceId(), pluginVersion.getVersion(), submission.getSubmittedBy()));
        events.publishEvent(new PluginReviewSubmittedEvent(task.getId(), plugin.getNamespaceId(),
                plugin.getPackageName(), pluginVersion.getVersion(), Instant.now()));
        audit.record(userId, "SUBMIT_REVIEW", "PLUGIN_VERSION", pluginVersion.getId(),
                requestId.current(), auditContext.clientIp(), auditContext.userAgent(),
                AuditDetail.of("version", version));
        return new PluginLifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "SUBMIT_REVIEW",
                pluginVersion.getStatus().name());
    }

    /**
     * 确认版本发布：私有插件无需审核，把扫描通过的版本立即送入代发队列。
     */
    @Transactional
    public PluginLifecycleMutationResponse confirmPublish(String namespace,
                                                          String slug,
                                                          String version,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNamespaceRoles,
                                                          AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        assertCanManageLifecycle(plugin, userId, userNamespaceRoles);
        if (plugin.getVisibility() != PluginVisibility.PRIVATE) {
            throw new DomainBadRequestException("plugin.error.confirmNotPrivate");
        }
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        if (pluginVersion.getStatus() != PluginVersionStatus.APPROVED
                && pluginVersion.getStatus() != PluginVersionStatus.SCAN_PASSED) {
            throw new DomainBadRequestException("plugin.error.versionConfirmNotUploaded", version);
        }
        if (!pluginVersion.getSubmissionSource().requiresPublication()) {
            throw new PluginApiException("PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE", "plugin.error.publishNotRetryable");
        }
        pluginVersion.queuePublishRetry(userId);
        versions.save(pluginVersion);
        audit.record(userId, "CONFIRM_PUBLISH", "PLUGIN_VERSION", pluginVersion.getId(),
                requestId.current(), auditContext.clientIp(), auditContext.userAgent(),
                AuditDetail.of("version", version));
        return new PluginLifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "CONFIRM_PUBLISH",
                pluginVersion.getStatus().name());
    }

    @Transactional(readOnly = true)
    public List<PluginGovernableVersion> governableVersions(String namespace,
                                                            String slug,
                                                            String userId,
                                                            Map<Long, NamespaceRole> userNamespaceRoles) {
        Plugin plugin = findPlugin(namespace, slug);
        assertCanManageLifecycle(plugin, userId, userNamespaceRoles);
        return versions.findByPluginId(plugin.getId()).stream()
                .filter(version -> version.getStatus() == PluginVersionStatus.PUBLISHED
                        || version.getStatus() == PluginVersionStatus.YANKED)
                .map(version -> new PluginGovernableVersion(version.getVersion(), version.getStatus()))
                .toList();
    }

    /**
     * 隐藏（下架）：只写 hidden 三列，不迁移 status、不改 latest 指针。
     * 平台治理权限，与技能侧 {@code hideSkill} 对齐；平台入口的角色闸门在控制器上。
     */
    @Transactional
    public PluginGovernanceResult hidePlugin(String namespace,
                                             String slug,
                                             String reason,
                                             String userId,
                                             Set<String> platformRoles,
                                             AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        assertPlatformAdmin(platformRoles);
        plugin.hide(userId);
        record(plugin, null, "PLUGIN_HIDDEN", AuditDetail.builder().put("reason", reason), userId, auditContext);
        return new PluginGovernanceResult(plugin.getStatus(), listed(plugin).isEmpty());
    }

    /**
     * 恢复上架：只清隐藏标记。恢复不是重新发布——不重算 latest 指针、不重校验扫描裁决，
     * 与技能侧 {@code unhideSkill} 一致；可见性仍由归档状态、可见范围与空间公开状态决定。
     */
    @Transactional
    public PluginGovernanceResult unhidePlugin(String namespace,
                                               String slug,
                                               String userId,
                                               Set<String> platformRoles,
                                               AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        assertPlatformAdmin(platformRoles);
        plugin.show();
        record(plugin, null, "PLUGIN_RESTORED", null, userId, auditContext);
        return new PluginGovernanceResult(plugin.getStatus(), listed(plugin).isEmpty());
    }

    /**
     * 转移归属人：只改 owner_id，created_by 保留创建人。仅 SUPER_ADMIN 可用。
     */
    @Transactional
    public PluginGovernanceResult transferOwner(String namespace,
                                                String slug,
                                                String newOwnerId,
                                                String userId,
                                                Set<String> platformRoles,
                                                AuditRequestContext auditContext) {
        assertPlatformAdmin(platformRoles);
        if (newOwnerId == null || newOwnerId.isBlank()) {
            throw new DomainBadRequestException("plugin.error.invalidOwner");
        }
        Plugin plugin = findPlugin(namespace, slug);
        String previousOwnerId = plugin.getOwnerId();
        plugin.transferOwner(newOwnerId.trim());
        audit.record(userId, "PLUGIN_OWNER_TRANSFERRED", "PLUGIN", plugin.getId(),
                requestId.current(), auditContext.clientIp(), auditContext.userAgent(),
                AuditDetail.builder().put("previousOwnerId", previousOwnerId)
                        .put("ownerId", newOwnerId.trim()).build());
        return new PluginGovernanceResult(plugin.getStatus(), !plugin.hasPublishedVersion());
    }

    /**
     * 恢复 npm 来源版本前的扫描闸门：恢复前仍要求裁决可放行，供可见性变更复用。
     * 调用方都已有事务（{@link #changeVersion} / {@code PluginVisibilityAppService}），这里不再单独开启。
     */
    PluginScanReport requireAllowedReport(Plugin plugin, PluginVersion version) {
        PluginScanReport report = reports.findLatestSucceededByVersionId(version.getId())
                .orElseThrow(() -> new DomainConflictException("plugin.error.versionNotYankable"));
        if (report.getVerdict() == PluginScanVerdict.RED && (report.getFingerprint() == null
                || waivers.findByFingerprint(plugin.getPackageName(), version.getVersion(), report.getFingerprint())
                        .filter(waiver -> waiver.isEffective()).isEmpty())) {
            throw new DomainConflictException("plugin.error.versionNotYankable");
        }
        return report;
    }

    /**
     * 撤下 / 恢复共用的版本状态迁移。恢复需要扫描可放行、npm 制品仍可取到。
     */
    private PluginGovernanceResult changeVersion(String namespace, String slug, String versionNumber, boolean unyank,
                                                 String reason, String userId,
                                                 Map<Long, NamespaceRole> userNamespaceRoles,
                                                 AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        assertCanManageLifecycle(plugin, userId, userNamespaceRoles);
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", plugin.getStatus());
        }
        PluginVersion version = findVersion(plugin.getId(), versionNumber);
        PluginVersionStatus source = unyank ? PluginVersionStatus.YANKED : PluginVersionStatus.PUBLISHED;
        if (version.getStatus() != source) {
            throw new PluginApiException("PLUGIN_CONFLICT_VERSION_NOT_YANKABLE", "plugin.error.versionNotYankable",
                    Map.of("version", versionNumber, "status", version.getStatus(),
                            "allowedFrom", List.of(source)));
        }
        if (unyank) {
            PluginScanReport report = requireAllowedReport(plugin, version);
            if (version.getSourceType() == PluginSourceType.NPM) {
                verifyArtifact(plugin, version);
            }
            version.attachScanReport(report.getId(), report.getVerdict());
            if (report.getVerdict() == PluginScanVerdict.RED) {
                version.markWaivedRed();
            }
            version.unyank(userId);
        } else {
            version.yank(userId);
        }
        List<PluginVersion> remaining = listed(plugin);
        if (remaining.isEmpty()) {
            plugin.clearLatestVersion();
        } else {
            plugin.pointToLatestVersion(remaining.getFirst().getId());
        }
        record(plugin, version, unyank ? "PLUGIN_VERSION_UNYANKED" : "PLUGIN_VERSION_YANKED",
                AuditDetail.builder().put("reason", reason).put("noInstallableVersions", remaining.isEmpty()),
                userId, auditContext);
        return new PluginGovernanceResult(plugin.getStatus(), remaining.isEmpty());
    }

    /** 复制已上架制品，只改写包内版本号；内容变化必须重扫，因此走一条新的提交单。 */
    private byte[] repackForRerelease(PluginVersion source, String targetVersion) {
        String key = source.getTarballKey();
        if (key == null || key.isBlank()) {
            throw new DomainConflictException("plugin.error.stagedPackagePurged");
        }
        PackageArchive archive;
        try (InputStream stream = objectStorage.getObject(key)) {
            archive = packageReader.read(stream, archiveLimits);
        } catch (IOException e) {
            throw new IllegalStateException("failed to read the stored package", e);
        }
        PackageArchive.File manifest = archive.findRootFile("package.json")
                .orElseThrow(() -> new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                        "plugin.error.invalidPackage", Map.of("sourceType", source.getSourceType().dbValue())));
        ObjectNode json;
        try {
            var node = mapper.readTree(manifest.bytes());
            if (!(node instanceof ObjectNode objectNode)) {
                throw new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                        "plugin.error.invalidPackage", Map.of("sourceType", source.getSourceType().dbValue()));
            }
            json = objectNode;
        } catch (IOException e) {
            throw new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                    "plugin.error.invalidPackage", Map.of("sourceType", source.getSourceType().dbValue()));
        }
        json.put("version", targetVersion);
        byte[] rewritten;
        try {
            rewritten = mapper.writeValueAsBytes(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to rewrite the package manifest", e);
        }
        List<PackageArchive.File> files = new ArrayList<>();
        for (PackageArchive.File file : archive.files()) {
            files.add(file.path().equals(manifest.path())
                    ? new PackageArchive.File(file.path(), rewritten)
                    : file);
        }
        return tarballNormalizer.normalize(new PackageArchive(files)).bytes();
    }

    /**
     * 恢复 npm 来源版本前确认制品仍在私服：私服删包后不能把索引指回一个取不到的版本。
     */
    private void verifyArtifact(Plugin plugin, PluginVersion version) {
        try {
            registry.resolveMetadata(plugin.getPackageName(), version.getVersion());
        } catch (PluginApiException e) {
            if (!"PLUGIN_NPM_PACKAGE_NOT_FOUND".equals(e.errorCode())) {
                throw e;
            }
            throw new PluginApiException("PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING",
                    "plugin.error.publishArtifactMissing", Map.of("version", version.getVersion()));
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
            objectStorage.deleteObjects(keys);
        } catch (RuntimeException e) {
            log.warn("Failed to delete plugin storage after commit: keyCount={}", keys.size(), e);
        }
    }

    private List<PluginVersion> listed(Plugin plugin) {
        return versions.findPublishedByPluginIdIn(List.of(plugin.getId()));
    }

    private AuditDetail.Builder affectedVersions(Plugin plugin) {
        return AuditDetail.builder().put("affectedVersions",
                versions.findByPluginId(plugin.getId()).stream().map(PluginVersion::getVersion).toList());
    }

    private void record(Plugin plugin, PluginVersion version, String event, AuditDetail.Builder detail,
                        String userId, AuditRequestContext auditContext) {
        index.markDirty();
        audit.record(userId, event, version == null ? "PLUGIN" : "PLUGIN_VERSION",
                version == null ? plugin.getId() : version.getId(),
                requestId.current(), auditContext.clientIp(), auditContext.userAgent(),
                detail == null ? null : detail.build());
    }

    private void assertCanManageLifecycle(Plugin plugin, String userId,
                                          Map<Long, NamespaceRole> userNamespaceRoles) {
        NamespaceRole namespaceRole = normalizeRoles(userNamespaceRoles).get(plugin.getNamespaceId());
        boolean canManage = plugin.getOwnerId().equals(userId)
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

    private Plugin findPlugin(String namespace, String slug) {
        String cleanNamespace = namespace.startsWith("@") ? namespace.substring(1) : namespace;
        Long namespaceId = namespaces.findBySlug(cleanNamespace)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", cleanNamespace))
                .getId();
        return plugins.findLockedByNamespaceIdAndSlug(namespaceId, slug).stream()
                .findFirst().orElseThrow(PluginLifecycleAppService::notFound);
    }

    private PluginVersion findVersion(Long pluginId, String version) {
        return versions.findByPluginIdAndVersion(pluginId, version)
                .orElseThrow(PluginLifecycleAppService::notFound);
    }

    private static String reason(AdminPluginActionRequest request) {
        return request == null ? null : request.reason();
    }

    private Map<Long, NamespaceRole> normalizeRoles(Map<Long, NamespaceRole> userNamespaceRoles) {
        return userNamespaceRoles != null ? userNamespaceRoles : Map.of();
    }

    private static DomainNotFoundException notFound() {
        return new DomainNotFoundException("error.notFound");
    }
}
