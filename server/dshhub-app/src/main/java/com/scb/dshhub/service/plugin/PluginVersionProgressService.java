package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;


import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.PluginVersionProgressResponse;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PluginVersionProgressService {
    private final PluginVersionRepository versions;
    private final PluginRepository plugins;
    private final PluginScanReportRepository reports;

    public PluginVersionProgressService(PluginVersionRepository versions, PluginRepository plugins,
                                        PluginScanReportRepository reports) {
        this.versions = versions;
        this.plugins = plugins;
        this.reports = reports;
    }

    @Transactional(readOnly = true)
    public PluginVersionProgressResponse get(Long versionId, String actorId,
                                             Map<Long, NamespaceRole> roles) {
        PluginVersion version = versions.findById(versionId)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", versionId));
        Plugin plugin = plugins.findById(version.getPluginId())
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", versionId));
        NamespaceRole role = roles == null ? null : roles.get(plugin.getNamespaceId());
        if (!actorId.equals(version.getCreatedBy())
                && role != NamespaceRole.OWNER && role != NamespaceRole.ADMIN) {
            throw new DomainForbiddenException("plugin.error.noPermission", "PLUGIN_AUTH_NO_PERMISSION", Map.of());
        }
        String verdict = version.getScanReportId() == null ? null
                : reports.findById(version.getScanReportId())
                    .map(report -> report.getVerdict() == null ? null : report.getVerdict().dbValue())
                    .orElse(null);
        return new PluginVersionProgressResponse(version.getId(), version.getStatus().name(),
                version.getScanAttempt(), verdict, version.isScanWaived(),
                version.getPublishAttempt(), version.getPublishError());
    }
}
