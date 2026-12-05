package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.archive.AssembledTarball;
import com.scb.dshhub.domain.plugin.archive.PluginPackageRebuildService;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 重新发布的编排：校验 → 取模板字节 → 重建 → 落一条新的提交单 → 写暂存区 → 审计。
 *
 * <p>重建本身（解包、改写 {@code package.json.version}、重新装配）已下沉到
 * {@link PluginPackageRebuildService}，由领域侧的 {@code PluginTarballAssembler} 端口注入
 * infra 的 tar.gz 实现。因此本类不再出现任何归档类型：换制品格式不需要改这个文件。
 *
 * <p>为什么重建要产出一条新的提交单：内容变了（版本号是包内容的一部分），
 * 已扫过的字节不再是被分发的字节，必须按新提交重扫、重审。
 */
@Service
public class PluginRereleaseAppService {

    private final PluginGovernanceService pluginGovernanceService;
    private final PluginVersionRepository pluginVersionRepository;
    private final PluginSubmitRepository pluginSubmitRepository;
    private final ObjectStorageService objectStorageService;
    private final PluginPackageRebuildService rebuildService;
    private final ArchiveLimits archiveLimits;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;

    public PluginRereleaseAppService(PluginGovernanceService pluginGovernanceService,
                                     PluginVersionRepository pluginVersionRepository,
                                     PluginSubmitRepository pluginSubmitRepository,
                                     ObjectStorageService objectStorageService,
                                     PluginPackageRebuildService rebuildService,
                                     ArchiveLimits archiveLimits,
                                     AuditLogService auditLogService,
                                     RequestIdAccessor requestIdAccessor) {
        this.pluginGovernanceService = pluginGovernanceService;
        this.pluginVersionRepository = pluginVersionRepository;
        this.pluginSubmitRepository = pluginSubmitRepository;
        this.objectStorageService = objectStorageService;
        this.rebuildService = rebuildService;
        this.archiveLimits = archiveLimits;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
    }

    /**
     * 复制已上架版本，生成一条待处理的新提交单（{@code status=RECEIVED}）。
     */
    @Transactional
    public PluginSubmit rerelease(Plugin plugin,
                                 PluginVersion source,
                                 String targetVersion,
                                 String actorUserId,
                                 Map<Long, NamespaceRole> userNamespaceRoles,
                                 AuditRequestContext auditContext) {
        pluginGovernanceService.assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles);
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", plugin.getStatus());
        }
        String target = targetVersion == null ? "" : targetVersion.trim();
        if (target.isEmpty()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        if (source.getStatus() != PluginVersionStatus.PUBLISHED) {
            throw new DomainBadRequestException("plugin.error.versionNotPublished", source.getVersion());
        }
        if (!source.getSubmissionSource().requiresPublication()) {
            throw new DomainBadRequestException("plugin.error.rereleaseUnsupportedSource",
                    source.getSourceType().dbValue());
        }
        if (target.equals(source.getVersion())
                || pluginVersionRepository.findByPluginIdAndVersion(plugin.getId(), target).isPresent()) {
            throw new DomainBadRequestException("plugin.error.versionExists", target);
        }
        if (pluginSubmitRepository.findActiveByPackageNameAndVersion(plugin.getPackageName(), target).isPresent()) {
            throw new DomainConflictException("PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT");
        }
        AssembledTarball repacked = repack(source, target);
        PluginSubmit submission = new PluginSubmit(plugin.getNamespaceId(), actorUserId,
                source.getSubmissionSource(), plugin.getPackageName(), target);
        submission.setSourcePayload(PluginSubmitPayload.archive(target + ".tgz", plugin.getVisibility()));
        PluginSubmit saved = pluginSubmitRepository.save(submission);
        pluginSubmitRepository.flush();
        String stagedKey = PluginMarketContract.stagingObjectKey(String.valueOf(saved.getId()));
        try (ByteArrayInputStream stream = new ByteArrayInputStream(repacked.bytes())) {
            objectStorageService.putObject(stagedKey, stream, repacked.size(), "application/gzip");
        } catch (IOException e) {
            throw new IllegalStateException("failed to stage the rereleased package", e);
        }
        saved.setStagedTarballKey(stagedKey);
        saved.setTarballSha512(repacked.sha512());
        pluginSubmitRepository.save(saved);
        auditLogService.record(actorUserId, "RERELEASE_PLUGIN_VERSION", "PLUGIN_VERSION", source.getId(),
                requestIdAccessor.current(), auditContext.clientIp(), auditContext.userAgent(),
                AuditDetail.builder().put("sourceVersion", source.getVersion()).put("targetVersion", target)
                        .put("submissionId", saved.getId()).build());
        return saved;
    }

    /**
     * 取回模板制品字节并重建。摘要直接取装配结果，不在这里重算——重算等于允许
     * 「写出去的字节」与「登记的 sha512」来自两次不同的计算。
     */
    private AssembledTarball repack(PluginVersion source, String targetVersion) {
        String key = source.getTarballKey();
        if (key == null || key.isBlank()) {
            throw new DomainConflictException("plugin.error.stagedPackagePurged");
        }
        try (InputStream stream = objectStorageService.getObject(key)) {
            return rebuildService.rebuildWithVersion(stream, targetVersion, archiveLimits,
                    source.getSourceType());
        } catch (IOException e) {
            throw new IllegalStateException("failed to read the stored package", e);
        }
    }
}
