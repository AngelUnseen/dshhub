package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.service.PluginLabelService;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PluginLabelAppService {
    private final NamespaceRepository namespaceRepository;
    private final PluginRepository pluginRepository;
    private final PluginLabelService pluginLabelService;
    private final PluginIndexService pluginIndexService;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final Clock clock;

    public PluginLabelAppService(NamespaceRepository namespaceRepository, PluginRepository pluginRepository,
                                 PluginLabelService pluginLabelService, PluginIndexService pluginIndexService,
                                 AuditLogService auditLogService, RequestIdAccessor requestIdAccessor, Clock clock) {
        this.namespaceRepository = namespaceRepository;
        this.pluginRepository = pluginRepository;
        this.pluginLabelService = pluginLabelService;
        this.pluginIndexService = pluginIndexService;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.clock = clock;
    }

    @Transactional
    public void change(String namespace, String slug, String labelSlug, PluginVisibilityActor actor,
                       boolean attach, AuditRequestContext context) {
        Plugin plugin = namespaceRepository.findBySlug(namespace).map(Namespace::getId)
                .flatMap(id -> pluginRepository.findLockedPublishedByNamespaceIdAndSlug(id, slug).stream().findFirst())
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        if (pluginLabelService.change(plugin, labelSlug, actor, attach)) {
            plugin.touch(clock.instant());
            pluginIndexService.markDirty();
            auditLogService.record(actor.id(), attach ? "PLUGIN_LABEL_ATTACH" : "PLUGIN_LABEL_DETACH",
                    "PLUGIN", plugin.getId(), requestIdAccessor.current(), context.clientIp(),
                    context.userAgent(), AuditDetail.of("labelSlug", labelSlug));
        }
    }

}
