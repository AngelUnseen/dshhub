package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PluginGovernanceService {
    private final NamespaceRepository namespaces;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginScanReportRepository reports;
    private final PluginScanWaiverRepository waivers;
    private final NpmRegistryPort registry;
    private final PluginIndexService index;
    private final AuditLogService audit;
    private final RequestIdAccessor requestId;

    public PluginGovernanceService(NamespaceRepository namespaces, PluginRepository plugins,
                                   PluginVersionRepository versions, PluginScanReportRepository reports,
                                   PluginScanWaiverRepository waivers, NpmRegistryPort registry,
                                   PluginIndexService index, AuditLogService audit, RequestIdAccessor requestId) {
        this.namespaces = namespaces;
        this.plugins = plugins;
        this.versions = versions;
        this.reports = reports;
        this.waivers = waivers;
        this.registry = registry;
        this.index = index;
        this.audit = audit;
        this.requestId = requestId;
    }

    public enum LifecycleAction { HIDE, RESTORE }
    public enum VersionAction { YANK, UNYANK }

    public record Actor(PluginVisibilityActor identity, boolean platformAdmin) {
        boolean canManage(Plugin plugin) {
            return platformAdmin || identity.adminNamespaceIds().contains(plugin.getNamespaceId());
        }
    }

    public record PluginGovernanceResult(PluginStatus status, boolean noInstallableVersions) {}
    public record PluginGovernableVersion(String version, PluginVersionStatus status) {}

    @Transactional(readOnly = true)
    public List<PluginGovernableVersion> governableVersions(String namespace, String slug, Actor actor) {
        Long namespaceId = namespaces.findBySlug(namespace).orElseThrow(PluginGovernanceService::notFound).getId();
        Plugin plugin = plugins.findByNamespaceIdAndSlug(namespaceId, slug).stream()
                .findFirst().orElseThrow(PluginGovernanceService::notFound);
        requirePermission(actor.canManage(plugin) || actor.identity().isAuthorOf(plugin));
        return versions.findByPluginId(plugin.getId()).stream()
                .filter(version -> version.getStatus() == PluginVersionStatus.PUBLISHED
                        || version.getStatus() == PluginVersionStatus.YANKED)
                .map(version -> new PluginGovernableVersion(version.getVersion(), version.getStatus()))
                .toList();
    }

    public PluginGovernanceResult lifecycle(String namespace, String slug, LifecycleAction action, String reasonCode,
                            Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin));
        if (action == LifecycleAction.HIDE) {
            plugin.hide(actor.identity().id());
        } else {
            List<PluginVersion> listed = listed(plugin);
            if (listed.isEmpty()) {
                throw new DomainConflictException("plugin.error.noInstallableVersions");
            }
            PluginVersion latest = listed.getFirst();
            PluginScanReport report = requireAllowedReport(plugin, latest);
            plugin.show();
            plugin.pointToLatestVersion(latest.getId(), report.getVerdict());
        }
        record(plugin, null, action == LifecycleAction.HIDE ? "PLUGIN_HIDDEN" : "PLUGIN_RESTORED",
                AuditDetail.builder().put("reasonCode", reasonCode == null ? "MANUAL" : reasonCode), actor, request);
        return new PluginGovernanceResult(plugin.getStatus(), listed(plugin).isEmpty());
    }

    /**
     * 隐藏治理：与「下架」共用同一个 hidden 布尔（技能侧同构），不迁移 status。
     * 权限沿用现有 canManage（平台 admin 或空间 admin），审计与索引标脏复用 record。
     */
    public PluginGovernanceResult setHidden(String namespace, String slug, boolean hidden,
                                            Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin));
        if (hidden) {
            plugin.hide(actor.identity().id());
        } else {
            plugin.show();
        }
        record(plugin, null, hidden ? "PLUGIN_SET_HIDDEN" : "PLUGIN_SET_VISIBLE",
                AuditDetail.builder().put("hidden", hidden), actor, request);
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
        return new PluginGovernanceResult(plugin.getStatus(), listed(plugin).isEmpty());
    }

    public PluginGovernanceResult changeVersion(String namespace, String slug, String versionNumber, VersionAction action,
                                String reasonCode, Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin) || actor.identity().isAuthorOf(plugin));
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", plugin.getStatus());
        }
        PluginVersion version = versions.findByPluginIdAndVersion(plugin.getId(), versionNumber)
                .orElseThrow(PluginGovernanceService::notFound);
        boolean yank = action == VersionAction.YANK;
        PluginVersionStatus target = yank ? PluginVersionStatus.YANKED : PluginVersionStatus.PUBLISHED;
        PluginVersionStatus source = yank ? PluginVersionStatus.PUBLISHED : PluginVersionStatus.YANKED;
        if (version.getStatus() == target) {
            return new PluginGovernanceResult(plugin.getStatus(), listed(plugin).isEmpty());
        }
        if (version.getStatus() != source) {
            throw new PluginApiException("PLUGIN_CONFLICT_VERSION_NOT_YANKABLE", "plugin.error.versionNotYankable",
                    Map.of("version", versionNumber, "status", version.getStatus(), "allowedFrom", List.of(source)));
        }

        if (yank) {
            version.yank(actor.identity().id());
        } else {
            PluginScanReport report = requireAllowedReport(plugin, version);
            switch (version.getSourceType()) {
                case NPM -> verifyArtifact(plugin, version);
                case GIT -> { }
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
            PluginVersion latest = remaining.getFirst();
            plugin.pointToLatestVersion(latest.getId(), latest.getScanVerdict());
        }
        record(plugin, version, yank ? "PLUGIN_VERSION_YANKED" : "PLUGIN_VERSION_UNYANKED",
                AuditDetail.builder().put("reasonCode", reasonCode).put("noInstallableVersions", remaining.isEmpty()),
                actor, request);
        return new PluginGovernanceResult(plugin.getStatus(), remaining.isEmpty());
    }

    /**
     * 归档：与技能侧 archive 同义——禁止新版本与分发、元数据保留、包名继续占用。
     * 幂等；已归档再调只写一次审计。
     *
     * <p>{@code reason} 只进审计（{@code audit_log}），不落插件行：归档时间与操作人
     * 分别由 {@code updated_at} / {@code updated_by} 承载。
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
     */
    public PluginGovernanceResult unarchive(String namespace, String slug, String reason, Actor actor,
                                            AuditRequestContext request) {
        Plugin plugin = load(namespace, slug);
        requirePermission(actor.canManage(plugin));
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            plugin.unarchive(actor.identity().id());
            record(plugin, null, "PLUGIN_UNARCHIVED",
                    affectedVersions(plugin).put("reason", reason).put("hidden", plugin.isHidden()), actor, request);
        }
        return new PluginGovernanceResult(plugin.getStatus(), !plugin.hasPublishedVersion());
    }

    private Plugin load(String namespace, String slug) {
        Long namespaceId = namespaces.findBySlug(namespace).orElseThrow(PluginGovernanceService::notFound).getId();
        return plugins.findLockedByNamespaceIdAndSlug(namespaceId, slug).stream()
                .findFirst().orElseThrow(PluginGovernanceService::notFound);
    }

    private List<PluginVersion> listed(Plugin plugin) {
        return versions.findPublishedByPluginIdIn(List.of(plugin.getId()));
    }

    private PluginScanReport requireAllowedReport(Plugin plugin, PluginVersion version) {
        PluginScanReport report = reports.findLatestSucceededByVersionId(version.getId())
                .orElseThrow(() -> new DomainConflictException("plugin.error.versionNotYankable"));
        if (report.getVerdict() == PluginScanVerdict.RED && (report.getFingerprint() == null
                || waivers.findByFingerprint(plugin.getPackageName(), version.getVersion(), report.getFingerprint())
                        .filter(waiver -> waiver.isEffective()).isEmpty())) {
            throw new DomainConflictException("plugin.error.versionNotYankable");
        }
        return report;
    }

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

    private AuditDetail.Builder affectedVersions(Plugin plugin) {
        return AuditDetail.builder().put("affectedVersions",
                versions.findByPluginId(plugin.getId()).stream().map(PluginVersion::getVersion).toList());
    }

    private void record(Plugin plugin, PluginVersion version, String event, AuditDetail.Builder detail,
                        Actor actor, AuditRequestContext request) {
        index.markDirty();
        audit.record(actor.identity().id(), event, version == null ? "PLUGIN" : "PLUGIN_VERSION",
                version == null ? plugin.getId() : version.getId(),
                requestId.current(), request.clientIp(), request.userAgent(), detail.build());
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
