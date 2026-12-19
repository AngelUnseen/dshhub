package com.scb.dshhub.service;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.skill.SkillOwnerAccessPolicy;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.service.PluginLabelService;
import com.scb.dshhub.domain.security.ScanTask;
import com.scb.dshhub.domain.security.SecuritySubjectType;
import com.scb.dshhub.domain.security.ScannerType;
import com.scb.dshhub.domain.security.SecurityAuditRepository;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillRepository;
import com.scb.dshhub.domain.skill.SkillVersion;
import com.scb.dshhub.domain.skill.SkillVersionRepository;
import com.scb.dshhub.domain.skill.SkillVersionStatus;
import com.scb.dshhub.dto.LifecycleMutationResponse;
import com.scb.dshhub.storage.ObjectStorageService;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SecurityScanRetryAppService {
    private final SkillOwnerAccessPolicy ownerAccess;

    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;
    private final SecurityAuditRepository securityAuditRepository;
    private final SecurityScanService securityScanService;
    private final ObjectStorageService objectStorageService;
    private final AuditLogService auditLogService;
    private final PluginRepository plugins;
    private final PluginVersionRepository pluginVersions;
    private final NamespaceRepository namespaces;

    public SecurityScanRetryAppService(SkillOwnerAccessPolicy ownerAccess, SkillRepository skillRepository,
                                       SkillVersionRepository skillVersionRepository,
                                       SecurityAuditRepository securityAuditRepository,
                                       SecurityScanService securityScanService,
                                       ObjectStorageService objectStorageService,
                                       AuditLogService auditLogService,
                                       PluginRepository plugins,
                                       PluginVersionRepository pluginVersions,
                                       NamespaceRepository namespaces) {
        this.ownerAccess = ownerAccess;
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
        this.securityAuditRepository = securityAuditRepository;
        this.securityScanService = securityScanService;
        this.objectStorageService = objectStorageService;
        this.auditLogService = auditLogService;
        this.plugins = plugins;
        this.pluginVersions = pluginVersions;
        this.namespaces = namespaces;
    }

    @Transactional
    public LifecycleMutationResponse retry(Long skillId,
                                                Long versionId,
                                                String userId,
                                                Set<String> platformRoles,
                                                Map<Long, NamespaceRole> namespaceRoles,
                                                AuditRequestContext auditContext) {
        Skill skill = skillRepository.findById(skillId)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.notFound", skillId));
        authorize(skill, userId, platformRoles, namespaceRoles);

        SkillVersionStatus observedStatus = skillVersionRepository.findStatusByIdAndSkillId(versionId, skillId)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.version.notFound", versionId));
        if (observedStatus != SkillVersionStatus.SCAN_FAILED
                && observedStatus != SkillVersionStatus.SCANNING) {
            throw new DomainBadRequestException("error.security.scan.retry.status", observedStatus);
        }
        if (!securityScanService.isEnabled()) {
            throw new DomainBadRequestException("error.security.scan.retry.disabled");
        }

        String bundleKey = bundleKey(skillId, versionId);
        if (observedStatus == SkillVersionStatus.SCAN_FAILED
                && !objectStorageService.exists(bundleKey)) {
            throw new DomainBadRequestException("error.security.scan.retry.bundleMissing");
        }

        SkillVersion version = skillVersionRepository.findByIdForUpdate(versionId)
                .filter(candidate -> candidate.getSkillId().equals(skillId))
                .orElseThrow(() -> new DomainBadRequestException("error.skill.version.notFound", versionId));

        if (version.getStatus() == SkillVersionStatus.SCANNING && hasActiveAttempt(versionId)) {
            return response(skillId, versionId);
        }
        if (version.getStatus() != SkillVersionStatus.SCAN_FAILED) {
            throw new DomainBadRequestException("error.security.scan.retry.status", version.getStatus());
        }

        ScanTask task = securityScanService.retryStoredBundleScan(version, bundleKey, userId);
        auditLogService.record(
                userId,
                AuditAction.RETRY_SECURITY_SCAN,
                "SKILL_VERSION",
                versionId,
                null,
                auditContext.clientIp(),
                auditContext.userAgent(),
                AuditDetail.of("taskId", task.taskId(), "version", version.getVersion())
        );
        return response(skillId, versionId);
    }

    /**
     * 插件版本的重扫：与技能侧同一判据（只有 {@code SCAN_FAILED} 可重扫、{@code SCANNING} 幂等返回），
     * 差别只在制品来源——插件复用受理时冻结的 tarball，不需要重新打包。
     */
    @Transactional
    public LifecycleMutationResponse retryPlugin(String namespaceSlug,
                                                 String slug,
                                                 String version,
                                                 String userId,
                                                 Set<String> platformRoles,
                                                 Map<Long, NamespaceRole> namespaceRoles,
                                                 AuditRequestContext auditContext) {
        Plugin plugin = plugins.findByNamespaceIdAndSlug(
                        namespaceId(namespaceSlug), slug)
                .orElseThrow(() -> new DomainBadRequestException("plugin.error.notFound"));
        if (!canManagePlugin(plugin, userId, platformRoles, namespaceRoles)) {
            throw new DomainForbiddenException("plugin.error.noPermission", "PLUGIN_AUTH_NO_PERMISSION", Map.of());
        }
        PluginVersion row = pluginVersions.findByPluginIdAndVersion(plugin.getId(), version)
                .orElseThrow(() -> new DomainBadRequestException("plugin.error.versionNotFound"));

        if (row.getStatus() != PluginVersionStatus.SCAN_FAILED
                && row.getStatus() != PluginVersionStatus.SCANNING) {
            throw new DomainBadRequestException("error.security.scan.retry.status", row.getStatus());
        }
        if (!securityScanService.isEnabled()) {
            throw new DomainBadRequestException("error.security.scan.retry.disabled");
        }
        String tarballKey = row.getTarballKey();
        if (tarballKey == null || tarballKey.isBlank()) {
            throw new DomainBadRequestException("error.security.scan.retry.bundleMissing");
        }
        if (row.getStatus() == PluginVersionStatus.SCANNING && hasActiveAttempt(
                row.getId(), ScannerType.PLUGIN_SCANNER)) {
            return pluginResponse(plugin, row);
        }
        if (row.getStatus() != PluginVersionStatus.SCAN_FAILED) {
            throw new DomainBadRequestException("error.security.scan.retry.status", row.getStatus());
        }
        if (!objectStorageService.exists(tarballKey)) {
            throw new DomainBadRequestException("error.security.scan.retry.bundleMissing");
        }

        securityScanService.triggerScan(row.getId(), tarballKey, userId, pluginScanOptions(plugin, row));
        auditLogService.record(
                userId,
                AuditAction.RETRY_SECURITY_SCAN,
                "PLUGIN_VERSION",
                row.getId(),
                null,
                auditContext.clientIp(),
                auditContext.userAgent(),
                AuditDetail.of("version", row.getVersion(), "scanner", ScannerType.PLUGIN_SCANNER.getValue())
        );
        return pluginResponse(plugin, row);
    }

    /** 扫描坐标系同受理时一致：npm 用 {@code name@version}，git 钉住冻结的 commit。 */
    private static Map<String, String> pluginScanOptions(Plugin plugin, PluginVersion row) {
        String spec = row.getGitCommit() == null || row.getGitCommit().isBlank()
                ? plugin.getPackageName() + "@" + row.getVersion()
                : row.getGitUrl() + "@" + row.getGitCommit();
        return Map.of("packageName", plugin.getPackageName(), "version", row.getVersion(), "spec", spec);
    }

    private boolean canManagePlugin(Plugin plugin, String userId, Set<String> platformRoles,
                                    Map<Long, NamespaceRole> namespaceRoles) {
        return PluginLabelService.canManage(plugin, userId,
                namespaceRoles == null ? Map.of() : namespaceRoles,
                platformRoles == null ? Set.of() : platformRoles);
    }

    private Long namespaceId(String namespaceSlug) {
        return namespaces.findBySlug(namespaceSlug)
                .map(com.scb.dshhub.domain.namespace.Namespace::getId)
                .orElseThrow(() -> new DomainBadRequestException("namespace.not_found", namespaceSlug));
    }

    private LifecycleMutationResponse pluginResponse(Plugin plugin, PluginVersion row) {
        return new LifecycleMutationResponse(plugin.getId(), row.getId(), "RETRY_SECURITY_SCAN", "SCANNING");
    }

    private void authorize(Skill skill,
                           String userId,
                           Set<String> platformRoles,
                           Map<Long, NamespaceRole> namespaceRoles) {
        Set<String> roles = platformRoles != null ? platformRoles : Set.of();
        Map<Long, NamespaceRole> memberships = namespaceRoles != null ? namespaceRoles : Map.of();
        NamespaceRole namespaceRole = memberships.get(skill.getNamespaceId());
        if (!roles.contains("SKILL_ADMIN")) {
            ownerAccess.assertCanWrite(skill, userId, roles);
        }
        boolean allowed = skill.getOwnerId().equals(userId)
                || namespaceRole == NamespaceRole.OWNER
                || namespaceRole == NamespaceRole.ADMIN
                || roles.contains("SUPER_ADMIN")
                || roles.contains("SKILL_ADMIN");
        if (!allowed) {
            throw new DomainForbiddenException("error.forbidden");
        }
    }

    private boolean hasActiveAttempt(Long versionId) {
        return hasActiveAttempt(versionId, ScannerType.SKILL_SCANNER);
    }

    private boolean hasActiveAttempt(Long versionId, ScannerType scannerType) {
        return securityAuditRepository
                .findLatestActiveByVersionIdAndScannerType(versionId, scannerType)
                .filter(audit -> audit.getScannedAt() == null)
                .isPresent();
    }

    private String bundleKey(Long skillId, Long versionId) {
        return String.format("packages/%d/%d/bundle.zip", skillId, versionId);
    }

    private LifecycleMutationResponse response(Long skillId, Long versionId) {
        return new LifecycleMutationResponse(skillId, versionId, "RETRY_SECURITY_SCAN", "SCANNING");
    }
}
