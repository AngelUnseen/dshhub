package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.archive.AssembledTarball;
import com.scb.dshhub.domain.plugin.archive.PluginPackageRebuildService;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.infra.plugin.archive.PackageArchive;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 重新发布的编排：校验 → 取模板字节 → 重建 → 建一条 {@code DRAFT} 版本 → 按版本 ID 暂存 → 审计。
 *
 * <p>重建本身（解包、改写 {@code package.json.version}、重新装配）已下沉到
 * {@link PluginPackageRebuildService}，由领域侧的 {@code PluginTarballAssembler} 端口注入
 * infra 的 tar.gz 实现。因此本类不再出现任何归档类型：换制品格式不需要改这个文件。
 *
 * <p>为什么重建要产出一条新的版本：内容变了（版本号是包内容的一部分），已扫过的字节不再是被分发的
 * 字节，必须按新版本重扫、重审。创建 {@code DRAFT} 版本即是派发：版本扫描 worker 只认
 * {@code plugin_version} 的到期行，不需要、也不允许再写一条提交单。
 */
@Service
public class PluginRereleaseAppService {

    private static final Logger log = LoggerFactory.getLogger(PluginRereleaseAppService.class);

    private final PluginGovernanceService pluginGovernanceService;
    private final PluginVersionRepository pluginVersionRepository;
    private final ObjectStorageService objectStorageService;
    private final PluginPackageRebuildService rebuildService;
    private final ArchiveLimits archiveLimits;
    private final PluginVersionArtifactWriter artifactWriter;
    private final TarGzPackageReader tarGzPackageReader;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private com.scb.dshhub.domain.security.SecurityScanService securityScanService;
    private PluginVersionStateService versionState;

    public PluginRereleaseAppService(PluginGovernanceService pluginGovernanceService,
                                     PluginVersionRepository pluginVersionRepository,
                                     ObjectStorageService objectStorageService,
                                     PluginPackageRebuildService rebuildService,
                                     ArchiveLimits archiveLimits,
                                     PluginVersionArtifactWriter artifactWriter,
                                     TarGzPackageReader tarGzPackageReader,
                                     AuditLogService auditLogService,
                                     RequestIdAccessor requestIdAccessor) {
        this.pluginGovernanceService = pluginGovernanceService;
        this.pluginVersionRepository = pluginVersionRepository;
        this.objectStorageService = objectStorageService;
        this.rebuildService = rebuildService;
        this.archiveLimits = archiveLimits;
        this.artifactWriter = artifactWriter;
        this.tarGzPackageReader = tarGzPackageReader;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
    }

    /**
     * 复制已上架版本，生成一条待扫描的新版本（{@code status=DRAFT}）。
     *
     * <p>返回新建版本：调用方据它给出 {@code versionId} 与状态；扫描由版本 worker 认领
     * {@code DRAFT} 行自动开始，不存在「提交单 ID 与版本 ID 两套标识」。
     */
    @Transactional
    public PluginVersion rerelease(Plugin plugin,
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
        AssembledTarball repacked = repack(source, target);
        PluginVersion rereleased = PluginVersion.newSubmission(plugin.getId(), target,
                PluginSourceType.NPM, source.getSubmissionSource(), actorUserId);
        rereleased.setSourcePayload(PluginSubmitPayload.archive(target + ".tgz", plugin.getVisibility()));
        rereleased.setNpmRegistry("");
        // 重新发布是同一份内容的再次上架，说明跟随源版本——与技能侧 PromotionService 复制
        // changelog 同口径；这里不是新的发布输入，不另开后门让调用方改写。
        rereleased.setChangelog(source.getChangelog());
        try {
            rereleased = pluginVersionRepository.save(rereleased);
            pluginVersionRepository.flush();
        } catch (DataIntegrityViolationException conflict) {
            throw new DomainBadRequestException("plugin.error.versionExists", target);
        }
        // 与首次受理同一条写入路径：按新的 versionId 写整包 + 逐文件，键不再带 staged 语义。
        PackageArchive archive = unpack(repacked.bytes());
        PluginVersionArtifactWriter.Written written =
                artifactWriter.write(rereleased.getId(), repacked.bytes(), archive);
        rereleased.recordArtifact(written.tarballKey(), written.tarballSizeBytes(),
                written.sha512(), written.fileCount(), written.totalSize());
        // 与首次受理同一条起点：PRIVATE 停 UPLOADED、其余等审核，随后交给统一扫描运行时。
        rereleased.setStatus(plugin.getVisibility() == PluginVisibility.PRIVATE
                ? PluginVersionStatus.UPLOADED : PluginVersionStatus.PENDING_REVIEW);
        pluginVersionRepository.save(rereleased);
        if (versionState != null) {
            versionState.openReviewIfNeeded(rereleased.getId(), plugin.getNamespaceId());
        }
        if (securityScanService != null) {
            securityScanService.triggerScan(rereleased.getId(), written.tarballKey(), actorUserId,
                    java.util.Map.of("packageName", plugin.getPackageName(), "version", target,
                            "spec", plugin.getPackageName() + "@" + target));
        }
        auditLogService.record(actorUserId, "RERELEASE_PLUGIN_VERSION", "PLUGIN_VERSION", rereleased.getId(),
                requestIdAccessor.current(), auditContext.clientIp(), auditContext.userAgent(),
                AuditDetail.builder().put("sourceVersion", source.getVersion()).put("targetVersion", target)
                        .put("sourceVersionId", source.getId()).build());
        return rereleased;
    }

    /** Optional so the re-release logic stays unit-testable without the scan runtime. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSecurityScanService(com.scb.dshhub.domain.security.SecurityScanService service) {
        this.securityScanService = service;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setVersionState(PluginVersionStateService service) {
        this.versionState = service;
    }

    /** 把重建出的整包解成逐文件视图；解包失败属于内部错误，不是用户输入问题。 */
    private PackageArchive unpack(byte[] bytes) {
        try {
            java.nio.file.Path temp = java.nio.file.Files.createTempFile("dshhub-rerelease-", ".tgz");
            try {
                java.nio.file.Files.write(temp, bytes);
                return tarGzPackageReader.read(temp, archiveLimits);
            } finally {
                java.nio.file.Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new IllegalStateException("failed to unpack the rereleased package", e);
        }
    }

    /**
     * 取回模板制品字节并重建。摘要直接取装配结果，不在这里重算——重算等于允许
     * 「写出去的字节」与「登记的 sha512」来自两次不同的计算。
     *
     * <p>优先读暂存键：受理时冻结的字节就是被审核、被分发的字节；{@code tarball_key}
     * 只在扫描完成后才有值，用于兼容早期已扫版本。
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
