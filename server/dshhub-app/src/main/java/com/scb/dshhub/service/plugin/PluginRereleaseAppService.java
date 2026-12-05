package com.scb.dshhub.service.plugin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.PackageArchive;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 重新发布的制品装配：以已上架版本为模板，只改写包内版本号，再走一条新的提交单。
 *
 * <p>为什么不放进领域层：复刻制品依赖 {@code TarGzPackageReader} / {@code NpmTarballNormalizer}
 * 这两个 infra 实现（{@code dshhub-domain} 依赖不到 {@code dshhub-infra}），因此打包留在应用层，
 * 状态迁移与提交单落库仍由 {@link PluginGovernanceService} 的同口径权限判定把关。
 */
@Service
public class PluginRereleaseAppService {

    private final PluginGovernanceService pluginGovernanceService;
    private final PluginVersionRepository pluginVersionRepository;
    private final PluginSubmitRepository pluginSubmitRepository;
    private final ObjectStorageService objectStorageService;
    private final TarGzPackageReader packageReader;
    private final NpmTarballNormalizer tarballNormalizer;
    private final ArchiveLimits archiveLimits;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final ObjectMapper objectMapper;

    public PluginRereleaseAppService(PluginGovernanceService pluginGovernanceService,
                                     PluginVersionRepository pluginVersionRepository,
                                     PluginSubmitRepository pluginSubmitRepository,
                                     ObjectStorageService objectStorageService,
                                     TarGzPackageReader packageReader,
                                     NpmTarballNormalizer tarballNormalizer,
                                     ArchiveLimits archiveLimits,
                                     AuditLogService auditLogService,
                                     RequestIdAccessor requestIdAccessor,
                                     ObjectMapper objectMapper) {
        this.pluginGovernanceService = pluginGovernanceService;
        this.pluginVersionRepository = pluginVersionRepository;
        this.pluginSubmitRepository = pluginSubmitRepository;
        this.objectStorageService = objectStorageService;
        this.packageReader = packageReader;
        this.tarballNormalizer = tarballNormalizer;
        this.archiveLimits = archiveLimits;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.objectMapper = objectMapper;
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
        byte[] repacked = repack(source, target);
        PluginSubmit submission = new PluginSubmit(plugin.getNamespaceId(), actorUserId,
                source.getSubmissionSource(), plugin.getPackageName(), target);
        submission.setSourcePayload(PluginSubmitPayload.archive(target + ".tgz", plugin.getVisibility()));
        PluginSubmit saved = pluginSubmitRepository.save(submission);
        pluginSubmitRepository.flush();
        String stagedKey = PluginMarketContract.stagingObjectKey(String.valueOf(saved.getId()));
        try (ByteArrayInputStream stream = new ByteArrayInputStream(repacked)) {
            objectStorageService.putObject(stagedKey, stream, repacked.length, "application/gzip");
        } catch (IOException e) {
            throw new IllegalStateException("failed to stage the rereleased package", e);
        }
        saved.setStagedTarballKey(stagedKey);
        saved.setTarballSha512(NpmTarballNormalizer.sha512Hex(repacked));
        pluginSubmitRepository.save(saved);
        auditLogService.record(actorUserId, "RERELEASE_PLUGIN_VERSION", "PLUGIN_VERSION", source.getId(),
                requestIdAccessor.current(), auditContext.clientIp(), auditContext.userAgent(),
                AuditDetail.builder().put("sourceVersion", source.getVersion()).put("targetVersion", target)
                        .put("submissionId", saved.getId()).build());
        return saved;
    }

    /** 复制已上架制品，只改写包内版本号；内容变化必须重扫，因此走一条新的提交单。 */
    private byte[] repack(PluginVersion source, String targetVersion) {
        String key = source.getTarballKey();
        if (key == null || key.isBlank()) {
            throw new DomainConflictException("plugin.error.stagedPackagePurged");
        }
        PackageArchive archive;
        try (InputStream stream = objectStorageService.getObject(key)) {
            archive = packageReader.read(stream, archiveLimits);
        } catch (IOException e) {
            throw new IllegalStateException("failed to read the stored package", e);
        }
        PackageArchive.File manifest = archive.findRootFile("package.json")
                .orElseThrow(() -> new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                        "plugin.error.invalidPackage", Map.of("sourceType", source.getSourceType().dbValue())));
        ObjectNode json;
        try {
            var node = objectMapper.readTree(manifest.bytes());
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
            rewritten = objectMapper.writeValueAsBytes(json);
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
}
