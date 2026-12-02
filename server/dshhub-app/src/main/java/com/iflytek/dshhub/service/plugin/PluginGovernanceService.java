package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.audit.AuditDetail;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.plugin.NpmRegistryPort;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginRepository;
import com.iflytek.dshhub.domain.plugin.PluginScanReport;
import com.iflytek.dshhub.domain.plugin.PluginScanReportRepository;
import com.iflytek.dshhub.domain.plugin.PluginScanVerdict;
import com.iflytek.dshhub.domain.plugin.PluginScanWaiverRepository;
import com.iflytek.dshhub.domain.plugin.PluginStatus;
import com.iflytek.dshhub.domain.plugin.PluginVersion;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVersionStatus;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityActor;
import com.iflytek.dshhub.domain.shared.exception.DomainConflictException;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.AuditRequestContext;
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
    public enum BlacklistAction { BLOCK, UNBLOCK }

    public record Actor(PluginVisibilityActor identity, boolean platformAdmin) {
        boolean canManage(Plugin plugin) {
            return platformAdmin || identity.adminNamespaceIds().contains(plugin.getNamespaceId());
        }
    }

    public record PluginGovernanceResult(PluginStatus status, boolean noInstallableVersions) {}
    public record PluginNameReleaseResult(Instant releasedAt, boolean reserved) {}
    public record PluginGovernableVersion(String version, PluginVersionStatus status) {}

    @Transactional(readOnly = true)
    public List<PluginGovernableVersion> governableVersions(String namespace, String slug, Actor actor) {
        Long namespaceId = namespaces.findBySlug(namespace).orElseThrow(PluginGovernanceService::notFound).getId();
        Plugin plugin = plugins.findByNamespaceIdAndSlug(namespaceId, slug).stream()
                .findFirst().orElseThrow(PluginGovernanceService::notFound);
        requirePermission(actor.canManage(plugin) || actor.identity().isAuthorOf(plugin));
        return versions.findByPluginId(plugin.getId()).stream()
                .filter(version -> version.getStatus() == PluginVersionStatus.LISTED
                        || version.getStatus() == PluginVersionStatus.YANKED)
                .map(version -> new PluginGovernableVersion(version.getVersion(), version.getStatus()))
                .toList();
    }

    public PluginGovernanceResult lifecycle(String namespace, String slug, LifecycleAction action, String reasonCode,
                            Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug, false);
        requirePermission(actor.canManage(plugin));
        if (action == LifecycleAction.HIDE) {
            plugin.hide(actor.identity().id(), reasonCode == null || reasonCode.isBlank() ? "MANUAL" : reasonCode);
        } else {
            List<PluginVersion> listed = listed(plugin);
            if (listed.isEmpty()) {
                throw new DomainConflictException("plugin.error.noInstallableVersions");
            }
            PluginVersion latest = listed.getFirst();
            for (PluginVersion candidate : listed) {
                if (!candidate.getId().equals(latest.getId()) && candidate.hasUnwaivedRedFinding()) {
                    requireAllowedReport(plugin, candidate);
                }
            }
            PluginScanReport report = requireAllowedReport(plugin, latest);
            plugin.restore(actor.identity().id());
            plugin.pointToLatestVersion(latest.getId(), report.getVerdict());
        }
        record(plugin, null, action == LifecycleAction.HIDE ? "PLUGIN_HIDDEN" : "PLUGIN_RESTORED",
                AuditDetail.builder().put("reasonCode", reasonCode == null ? "MANUAL" : reasonCode), actor, request);
        return new PluginGovernanceResult(plugin.getStatus(), listed(plugin).isEmpty());
    }

    public PluginGovernanceResult changeVersion(String namespace, String slug, String versionNumber, VersionAction action,
                                String reasonCode, Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug, false);
        requirePermission(actor.canManage(plugin) || actor.identity().isAuthorOf(plugin));
        if (plugin.getStatus() == PluginStatus.REMOVED || plugin.getStatus() == PluginStatus.BLOCKED) {
            throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", plugin.getStatus());
        }
        PluginVersion version = versions.findByPluginIdAndVersion(plugin.getId(), versionNumber)
                .orElseThrow(PluginGovernanceService::notFound);
        boolean yank = action == VersionAction.YANK;
        PluginVersionStatus target = yank ? PluginVersionStatus.YANKED : PluginVersionStatus.LISTED;
        PluginVersionStatus source = yank ? PluginVersionStatus.LISTED : PluginVersionStatus.YANKED;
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
            if (plugin.getStatus() == PluginStatus.LISTED) {
                plugin.hide(actor.identity().id(), "NO_INSTALLABLE_VERSIONS");
            }
        } else {
            PluginVersion latest = remaining.getFirst();
            plugin.pointToLatestVersion(latest.getId(), latest.getScanVerdict());
        }
        record(plugin, version, yank ? "PLUGIN_VERSION_YANKED" : "PLUGIN_VERSION_UNYANKED",
                AuditDetail.builder().put("reasonCode", reasonCode).put("noInstallableVersions", remaining.isEmpty()),
                actor, request);
        return new PluginGovernanceResult(plugin.getStatus(), remaining.isEmpty());
    }

    public PluginGovernanceResult remove(String namespace, String slug, String reason, Actor actor, AuditRequestContext request) {
        Plugin plugin = load(namespace, slug, false);
        requirePermission(actor.canManage(plugin));
        if (plugin.getStatus() != PluginStatus.REMOVED) {
            plugin.remove(actor.identity().id(), reason);
            record(plugin, null, "PLUGIN_REMOVED", affectedVersions(plugin).put("reason", reason), actor, request);
        }
        return new PluginGovernanceResult(plugin.getStatus(), true);
    }

    public PluginNameReleaseResult releaseName(String namespace, String slug, String reason, Actor actor,
                                     AuditRequestContext request) {
        requirePermission(actor.identity().superAdmin());
        Plugin plugin = load(namespace, slug, true);
        if (plugin.getStatus() != PluginStatus.REMOVED) {
            throw new PluginApiException("PLUGIN_CONFLICT_NOT_REMOVED", "plugin.error.notRemoved",
                    Map.of("status", plugin.getStatus()));
        }
        if (plugin.getNameReleasedAt() == null) {
            plugin.releaseName(actor.identity().id(), reason);
            record(plugin, null, "PLUGIN_NAME_RELEASED",
                    AuditDetail.builder().put("packageName", plugin.getPackageName()).put("reason", reason),
                    actor, request);
        }
        return new PluginNameReleaseResult(plugin.getNameReleasedAt(), plugins.findActiveByPackageName(plugin.getPackageName())
                .isPresent());
    }

    public PluginGovernanceResult blacklist(String namespace, String slug, BlacklistAction action, String reason,
                            Actor actor, AuditRequestContext request) {
        requirePermission(actor.identity().superAdmin());
        boolean block = action == BlacklistAction.BLOCK;
        Plugin plugin = load(namespace, slug, !block);
        if (block) {
            plugin.block(actor.identity().id(), reason);
        } else {
            plugin.unblock(actor.identity().id(), reason);
        }
        AuditDetail.Builder detail = affectedVersions(plugin).put("reason", reason);
        if (block) {
            detail.put("distribution", "NOT_FOUND").put("index", "DIRTY").put("submissions", "BLOCKED");
        }
        record(plugin, null, block ? "PLUGIN_BLOCKED" : "PLUGIN_UNBLOCKED", detail, actor, request);
        return new PluginGovernanceResult(plugin.getStatus(), listed(plugin).isEmpty());
    }

    private Plugin load(String namespace, String slug, boolean allowReleased) {
        Long namespaceId = namespaces.findBySlug(namespace).orElseThrow(PluginGovernanceService::notFound).getId();
        return plugins.findLockedByNamespaceIdAndSlug(namespaceId, slug, allowReleased).stream()
                .findFirst().orElseThrow(PluginGovernanceService::notFound);
    }

    private List<PluginVersion> listed(Plugin plugin) {
        return versions.findListedByPluginIdIn(List.of(plugin.getId()));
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
