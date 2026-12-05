package com.scb.dshhub.service.plugin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.PluginSubmitStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.review.ReviewTaskStatus;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.PluginLifecycleMutationResponse;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 插件生命周期治理：容器归档、版本撤下、平台级隐藏。
 *
 * <p>授权口径与技能侧 {@code SkillGovernanceService} 对齐：
 * <ul>
 *   <li>归档 / 取消归档 / 撤版 / 列出可治理版本：所有者或空间 ADMIN/OWNER；</li>
 *   <li>隐藏 / 恢复：平台治理权限（{@code SUPER_ADMIN}），空间管理员不参与。</li>
 * </ul>
 * 平台角色不从 portal 入口参与判定：平台管理员走 {@code /api/v1/admin/plugins} 的平台入口，
 * 与技能侧 {@code /api/v1/admin/skills} 同构。
 */
@Service
@Transactional
public class PluginGovernanceWorkFlowAppService {
    private static final Logger log = LoggerFactory.getLogger(PluginGovernanceWorkFlowAppService.class);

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

    public PluginGovernanceWorkFlowAppService(NamespaceRepository namespaces, PluginRepository plugins,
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

    public record Actor(PluginVisibilityActor identity) {
        boolean canManage(Plugin plugin) {
            return identity.superAdmin()
                    || identity.adminNamespaceIds().contains(plugin.getNamespaceId())
                    || identity.isAuthorOf(plugin);
        }

        boolean canGovern() {
            return identity.superAdmin();
        }
    }

    public record PluginGovernanceResult(PluginStatus status, boolean noInstallableVersions) {}
    public record PluginGovernableVersion(String version, PluginVersionStatus status) {}

    @Transactional(readOnly = true)
    public List<PluginGovernableVersion> governableVersions(String namespace, String slug, Actor actor) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin));
        return versions.findByPluginId(plugin.getId()).stream()
                .filter(version -> version.getStatus() == PluginVersionStatus.PUBLISHED
                        || version.getStatus() == PluginVersionStatus.YANKED)
                .map(version -> new PluginGovernableVersion(version.getVersion(), version.getStatus()))
                .toList();
    }

    /**
     * 归档：与技能侧 `archive` 同义——禁止新版本与分发，元数据保留，包名继续占用。
     * 幂等；已归档再调只写一次审计。所有者、空间 ADMIN/OWNER、SUPER_ADMIN 可用。
     */
    public PluginGovernanceResult archive(String namespace, String slug, String reason, Actor actor,
                                          AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin));
        boolean changed = plugin.getStatus() != PluginStatus.ARCHIVED;
        plugin.archive(actor.identity().id());
        if (changed) {
            record(plugin, null, "PLUGIN_ARCHIVED", affectedVersions(plugin).put("reason", reason), actor, request);
        }
        return new PluginGovernanceResult(plugin.getStatus(), !plugin.hasPublishedVersion());
    }

    /**
     * 取消归档：回到在用，但**不自动解除隐藏**——需要再走一次「恢复上架」才对外可见，
     * 避免误点取消归档直接把内容推回市场。
     *
     * <p>与技能侧 `unarchive` 一致：不重建 latest 指针（归档本身不清指针），
     * 也不因版本状态拒绝请求。
     */
    public PluginGovernanceResult unarchive(String namespace, String slug, String reason, Actor actor,
                                            AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin));
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            plugin.unarchive(actor.identity().id());
            record(plugin, null, "PLUGIN_UNARCHIVED",
                    AuditDetail.builder().put("reason", reason).put("hidden", plugin.isHidden()), actor, request);
        }
        return new PluginGovernanceResult(plugin.getStatus(), !plugin.hasPublishedVersion());
    }

    /**
     * 撤下已发布版本：{@code PUBLISHED -> YANKED}。容器状态、其余版本与包名占用都不变。
     */
    public PluginGovernanceResult yankVersion(String namespace, String slug, String versionNumber, String reason,
                                              Actor actor, AuditRequestContext request) {
        return changeVersion(namespace, slug, versionNumber, true, reason, actor, request);
    }

    /**
     * 恢复已撤下版本：{@code YANKED -> PUBLISHED}，制品仍在、不走代发。
     *
     * <p>这条反向能力**刻意保留**，与技能侧不同：npm 来源的同一个 {@code name@version}
     * 不能在私服重复发布，误撤后重新提交会撞版本冲突，恢复是唯一补救路径。
     * 恢复前仍要求扫描裁决可放行、npm 制品仍可取到。
     */
    public PluginGovernanceResult unyankVersion(String namespace, String slug, String versionNumber, String reason,
                                                Actor actor, AuditRequestContext request) {
        return changeVersion(namespace, slug, versionNumber, false, reason, actor, request);
    }

    private PluginGovernanceResult changeVersion(String namespace, String slug, String versionNumber, boolean yank,
                                                 String reason, Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin));
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", plugin.getStatus());
        }
        PluginVersion version = versions.findByPluginIdAndVersion(plugin.getId(), versionNumber)
                .orElseThrow(PluginGovernanceWorkFlowAppService::notFound);
        PluginVersionStatus target = yank ? PluginVersionStatus.YANKED : PluginVersionStatus.PUBLISHED;
        PluginVersionStatus source = yank ? PluginVersionStatus.PUBLISHED : PluginVersionStatus.YANKED;
        if (version.getStatus() != source) {
            throw new PluginApiException("PLUGIN_CONFLICT_VERSION_NOT_YANKABLE", "plugin.error.versionNotYankable",
                    Map.of("version", versionNumber, "status", version.getStatus(),
                            "allowedFrom", List.of(source)));
        }
        if (yank) {
            version.yank(actor.identity().id());
        } else {
            PluginScanReport report = requireAllowedReport(plugin, version);
            if (version.getSourceType() == PluginSourceType.NPM) {
                verifyArtifact(plugin, version);
            }
            version.attachScanReport(report.getId(), report.getVerdict());
            if (report.getVerdict() == PluginScanVerdict.RED) {
                version.markWaivedRed();
            }
            version.unyank(actor.identity().id());
        }
        List<PluginVersion> remaining = listed(plugin);
        if (remaining.isEmpty()) {
            plugin.clearLatestVersion();
        } else {
            plugin.pointToLatestVersion(remaining.getFirst().getId());
        }
        record(plugin, version, yank ? "PLUGIN_VERSION_YANKED" : "PLUGIN_VERSION_UNYANKED",
                AuditDetail.builder().put("reason", reason).put("noInstallableVersions", remaining.isEmpty()),
                actor, request);
        return new PluginGovernanceResult(plugin.getStatus(), remaining.isEmpty());
    }

    /**
     * 删除版本：只允许扫描通过（待审/待提交）与审核拒绝的版本；最后一版不可删。
     */
    public PluginLifecycleMutationResponse deleteVersion(String namespace, String slug, String versionNumber,
                                                         Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin));
        PluginVersion version = versions.findByPluginIdAndVersion(plugin.getId(), versionNumber)
                .orElseThrow(PluginGovernanceWorkFlowAppService::notFound);
        if (version.getStatus() != PluginVersionStatus.SCAN_PASSED
                && version.getStatus() != PluginVersionStatus.REJECTED) {
            throw new DomainBadRequestException("plugin.error.versionDeleteUnsupported", versionNumber);
        }
        if (versions.findByPluginId(plugin.getId()).size() <= 1) {
            throw new DomainBadRequestException("plugin.error.versionDeleteLastVersion", versionNumber);
        }
        reviewTasks.deleteBySubjectTypeAndSubjectVersionId(ReviewSubjectType.PLUGIN_VERSION, version.getId());
        submissions.detachVersion(version.getId());
        reports.detachVersion(version.getId());
        if (version.getId().equals(plugin.getLatestVersionId())) {
            PluginVersion latest = listed(plugin).stream().findFirst().orElse(null);
            if (latest == null) {
                plugin.clearLatestVersion();
            } else {
                plugin.pointToLatestVersion(latest.getId());
            }
            plugins.save(plugin);
            plugins.flush();
        }
        deleteStorageAfterCommit(version.getTarballKey() == null
                ? List.of() : List.of(version.getTarballKey()));
        versions.delete(version);
        audit.record(actor.identity().id(), "DELETE_PLUGIN_VERSION", "PLUGIN_VERSION", version.getId(),
                requestId.current(), request.clientIp(), request.userAgent(),
                AuditDetail.of("version", versionNumber));
        return new PluginLifecycleMutationResponse(plugin.getId(), version.getId(), "DELETE_VERSION", versionNumber);
    }

    /**
     * 撤回审核申请：{@code PENDING_REVIEW -> SCAN_PASSED}，提交单随版本一起退回。
     */
    public PluginLifecycleMutationResponse withdrawReview(String namespace, String slug, String versionNumber,
                                                          Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        PluginVersion version = versions.findByPluginIdAndVersion(plugin.getId(), versionNumber)
                .orElseThrow(PluginGovernanceWorkFlowAppService::notFound);
        if (version.getStatus() != PluginVersionStatus.PENDING_REVIEW) {
            throw new DomainBadRequestException("review.withdraw.not_pending", version.getId());
        }
        ReviewTask task = reviewTasks.findBySubjectTypeAndSubjectVersionIdAndStatus(
                        ReviewSubjectType.PLUGIN_VERSION, version.getId(), ReviewTaskStatus.PENDING)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found_for_version", version.getId()));
        if (!task.getSubmittedBy().equals(actor.identity().id())) {
            throw new DomainForbiddenException("review.withdraw.not_submitter");
        }
        PluginSubmit submission = submissions.findByPluginVersionId(version.getId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found_for_version", version.getId()));
        reviewTasks.delete(task);
        version.withdrawReview();
        versions.save(version);
        submission.toCanceled("REVIEW_WITHDRAWN");
        submissions.save(submission);
        audit.record(actor.identity().id(), "REVIEW_WITHDRAW", "PLUGIN_VERSION", version.getId(),
                requestId.current(), request.clientIp(), request.userAgent(),
                AuditDetail.of("version", versionNumber));
        return new PluginLifecycleMutationResponse(plugin.getId(), version.getId(), "WITHDRAW_REVIEW",
                version.getStatus().name());
    }

    /**
     * 提交版本审核：把撤回后停在 {@code SCAN_PASSED} 的版本重新送审，沿用同一条提交记录。
     */
    public PluginLifecycleMutationResponse submitForReview(String namespace, String slug, String versionNumber,
                                                           Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin));
        PluginVersion version = versions.findByPluginIdAndVersion(plugin.getId(), versionNumber)
                .orElseThrow(PluginGovernanceWorkFlowAppService::notFound);
        if (version.getStatus() != PluginVersionStatus.SCAN_PASSED) {
            throw new DomainBadRequestException("plugin.error.versionSubmitNotScanned", versionNumber);
        }
        PluginSubmit submission = submissions.findByPluginVersionId(version.getId())
                .orElseThrow(() -> new DomainBadRequestException("plugin.error.versionSubmitNotScanned", versionNumber));
        submission.reopenForReview();
        submissions.save(submission);
        version.markAwaitingReview();
        versions.save(version);
        ReviewTask task = reviewTasks.save(ReviewTask.forPluginVersion(version.getId(), plugin.getId(),
                plugin.getNamespaceId(), version.getVersion(), submission.getSubmittedBy()));
        events.publishEvent(new PluginReviewSubmittedEvent(task.getId(), plugin.getNamespaceId(),
                plugin.getPackageName(), version.getVersion(), Instant.now()));
        audit.record(actor.identity().id(), "SUBMIT_REVIEW", "PLUGIN_VERSION", version.getId(),
                requestId.current(), request.clientIp(), request.userAgent(),
                AuditDetail.of("version", versionNumber));
        return new PluginLifecycleMutationResponse(plugin.getId(), version.getId(), "SUBMIT_REVIEW",
                version.getStatus().name());
    }

    /**
     * 确认版本发布：私有插件无需审核，把扫描通过的版本立即送入代发队列。
     */
    public PluginLifecycleMutationResponse confirmPublish(String namespace, String slug, String versionNumber,
                                                          Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin));
        if (plugin.getVisibility() != PluginVisibility.PRIVATE) {
            throw new DomainBadRequestException("plugin.error.confirmNotPrivate");
        }
        PluginVersion version = versions.findByPluginIdAndVersion(plugin.getId(), versionNumber)
                .orElseThrow(PluginGovernanceWorkFlowAppService::notFound);
        if (version.getStatus() != PluginVersionStatus.APPROVED
                && version.getStatus() != PluginVersionStatus.SCAN_PASSED) {
            throw new DomainBadRequestException("plugin.error.versionConfirmNotUploaded", versionNumber);
        }
        if (!version.getSubmissionSource().requiresPublication()) {
            throw new PluginApiException("PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE", "plugin.error.publishNotRetryable");
        }
        version.queuePublishRetry(actor.identity().id());
        versions.save(version);
        audit.record(actor.identity().id(), "CONFIRM_PUBLISH", "PLUGIN_VERSION", version.getId(),
                requestId.current(), request.clientIp(), request.userAgent(),
                AuditDetail.of("version", versionNumber));
        return new PluginLifecycleMutationResponse(plugin.getId(), version.getId(), "CONFIRM_PUBLISH",
                version.getStatus().name());
    }

    /**
     * 重新发布版本：以已上架版本为模板，在保持内容不变的前提下用新版本号重新走一遍提交流程。
     */
    public PluginLifecycleMutationResponse rereleaseVersion(String namespace, String slug, String versionNumber,
                                                            String targetVersion, Actor actor,
                                                            AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin));
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", plugin.getStatus());
        }
        String target = targetVersion == null ? "" : targetVersion.trim();
        if (target.isEmpty()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        PluginVersion source = versions.findByPluginIdAndVersion(plugin.getId(), versionNumber)
                .orElseThrow(PluginGovernanceWorkFlowAppService::notFound);
        if (source.getStatus() != PluginVersionStatus.PUBLISHED) {
            throw new DomainBadRequestException("plugin.error.versionNotPublished", versionNumber);
        }
        if (!source.getSubmissionSource().requiresPublication()) {
            throw new DomainBadRequestException("plugin.error.rereleaseUnsupportedSource",
                    source.getSourceType().dbValue());
        }
        if (target.equals(versionNumber)
                || versions.findByPluginIdAndVersion(plugin.getId(), target).isPresent()) {
            throw new DomainBadRequestException("plugin.error.versionExists", target);
        }
        if (submissions.findActiveByPackageNameAndVersion(plugin.getPackageName(), target).isPresent()) {
            throw new DomainConflictException("PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT");
        }
        byte[] repacked = repackForRerelease(source, target);
        PluginSubmit submission = new PluginSubmit(plugin.getNamespaceId(), actor.identity().id(),
                source.getSubmissionSource(), plugin.getPackageName(), target);
        submission.setSourcePayload(PluginSubmitPayload.archive(target + ".tgz", plugin.getVisibility()));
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
        audit.record(actor.identity().id(), "RERELEASE_PLUGIN_VERSION", "PLUGIN_VERSION", source.getId(),
                requestId.current(), request.clientIp(), request.userAgent(),
                AuditDetail.builder().put("sourceVersion", versionNumber).put("targetVersion", target)
                        .put("submissionId", saved.getId()).build());
        return new PluginLifecycleMutationResponse(plugin.getId(), null, "RERELEASE_VERSION",
                PluginSubmitStatus.RECEIVED.name());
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

    /**
     * 隐藏（下架）：只写 hidden 三列，不迁移 status、不改 latest 指针。
     * 平台治理权限，与技能侧 `hideSkill` 对齐。
     */
    public PluginGovernanceResult hide(String namespace, String slug, String reason, Actor actor,
                                       AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canGovern());
        plugin.hide(actor.identity().id());
        record(plugin, null, "PLUGIN_HIDDEN", AuditDetail.builder().put("reason", reason), actor, request);
        return new PluginGovernanceResult(plugin.getStatus(), listed(plugin).isEmpty());
    }

    /**
     * 恢复上架：只清隐藏标记。恢复不是重新发布——不重算 latest 指针、不重校验扫描裁决，
     * 与技能侧 `unhideSkill` 一致；可见性仍由归档状态、可见范围与空间公开状态决定。
     */
    public PluginGovernanceResult unhide(String namespace, String slug, Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canGovern());
        plugin.show();
        record(plugin, null, "PLUGIN_RESTORED", null, actor, request);
        return new PluginGovernanceResult(plugin.getStatus(), listed(plugin).isEmpty());
    }

    /**
     * 转移归属人：只改 owner_id，created_by 保留创建人。仅 SUPER_ADMIN 可用。
     */
    public PluginGovernanceResult transferOwner(String namespace, String slug, String newOwnerId,
                                                Actor actor, AuditRequestContext request) {
        requirePermission(actor.identity().superAdmin());
        if (newOwnerId == null || newOwnerId.isBlank()) {
            throw new DomainBadRequestException("plugin.error.invalidOwner");
        }
        Plugin plugin = load(namespace, slug);
        String previousOwnerId = plugin.getOwnerId();
        plugin.transferOwner(newOwnerId.trim());
        audit.record(actor.identity().id(), "PLUGIN_OWNER_TRANSFERRED", "PLUGIN", plugin.getId(),
                requestId.current(), request.clientIp(), request.userAgent(),
                AuditDetail.builder().put("previousOwnerId", previousOwnerId)
                        .put("ownerId", newOwnerId.trim()).build());
        return new PluginGovernanceResult(plugin.getStatus(), !plugin.hasPublishedVersion());
    }

    /**
     * 解析插件：命名空间支持 {@code @ns} 前缀，与技能侧 {@code findSkill} 一致；
     * 命名空间缺失返回 400，插件缺失返回 404。
     */
    private Plugin load(String namespace, String slug) {
        String cleanNamespace = namespace.startsWith("@") ? namespace.substring(1) : namespace;
        Long namespaceId = namespaces.findBySlug(cleanNamespace)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", cleanNamespace))
                .getId();
        return plugins.findLockedByNamespaceIdAndSlug(namespaceId, slug).stream()
                .findFirst().orElseThrow(PluginGovernanceWorkFlowAppService::notFound);
    }

    private List<PluginVersion> listed(Plugin plugin) {
        return versions.findPublishedByPluginIdIn(List.of(plugin.getId()));
    }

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

    private AuditDetail.Builder affectedVersions(Plugin plugin) {        return AuditDetail.builder().put("affectedVersions",
                versions.findByPluginId(plugin.getId()).stream().map(PluginVersion::getVersion).toList());
    }

    private void record(Plugin plugin, PluginVersion version, String event, AuditDetail.Builder detail,
                        Actor actor, AuditRequestContext request) {
        index.markDirty();
        audit.record(actor.identity().id(), event, version == null ? "PLUGIN" : "PLUGIN_VERSION",
                version == null ? plugin.getId() : version.getId(),
                requestId.current(), request.clientIp(), request.userAgent(),
                detail == null ? null : detail.build());
    }

    private static void requirePermission(boolean allowed) {
        if (!allowed) {
            throw new PluginApiException("PLUGIN_AUTH_NO_PERMISSION", "plugin.error.noPermission");
        }
    }

    private static DomainNotFoundException notFound() {
        return new DomainNotFoundException("error.notFound");
    }
}
