package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.audit.AuditDetail;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.plugin.PluginReport;
import com.iflytek.dshhub.domain.plugin.PluginReportReason;
import com.iflytek.dshhub.domain.plugin.PluginReportRepository;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVersionStatus;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityActor;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityPolicy;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.AuditRequestContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PluginReportAppService {
    private final NamespaceRepository namespaces;
    private final PluginQueryService plugins;
    private final PluginNamespaceContexts namespaceContexts;
    private final PluginVersionRepository versions;
    private final PluginReportRepository reports;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;

    public PluginReportAppService(NamespaceRepository namespaces, PluginQueryService plugins,
                                  PluginNamespaceContexts namespaceContexts, PluginVersionRepository versions,
                                  PluginReportRepository reports, AuditLogService audit, RequestIdAccessor requestIds) {
        this.namespaces = namespaces;
        this.plugins = plugins;
        this.namespaceContexts = namespaceContexts;
        this.versions = versions;
        this.reports = reports;
        this.audit = audit;
        this.requestIds = requestIds;
    }

    @Transactional
    public long submit(String namespaceSlug, String slug, String reasonCode, String details, String version,
                       PluginVisibilityActor actor, AuditRequestContext context) {
        if (actor.id() == null) {
            throw new DomainForbiddenException("error.forbidden");
        }
        var namespace = namespaces.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        var plugin = plugins.findListedPlugin(namespace.getId(), slug)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        if (!PluginVisibilityPolicy.evaluate(plugin, namespaceContexts.contextOf(namespace), actor).canView()) {
            throw new DomainForbiddenException("error.forbidden");
        }
        PluginReportReason reason;
        try {
            reason = PluginReportReason.fromDbValue(reasonCode);
        } catch (IllegalArgumentException e) {
            throw new DomainBadRequestException("error.badRequest");
        }
        String normalizedDetails = details == null || details.isBlank() ? null : details.strip();
        if (reason == PluginReportReason.OTHER && normalizedDetails == null) {
            throw new DomainBadRequestException("error.badRequest");
        }
        if (version != null && versions.findByPluginIdAndVersion(plugin.getId(), version)
                .filter(value -> value.getStatus() == PluginVersionStatus.LISTED
                        || value.getStatus() == PluginVersionStatus.YANKED).isEmpty()) {
            throw new DomainNotFoundException("error.notFound");
        }
        PluginReport report = reports.save(new PluginReport(plugin.getId(), actor.id(), reason, normalizedDetails, version));
        audit.record(actor.id(), "PLUGIN_REPORT_SUBMITTED", "PLUGIN_REPORT", report.getId(), requestIds.current(),
                context.clientIp(), context.userAgent(), AuditDetail.of("reasonCode", reason.dbValue()));
        return report.getId();
    }
}
