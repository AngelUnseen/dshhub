package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityChange;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PluginVisibilityAppService {
    private final NamespaceRepository namespaces;
    private final PluginRepository plugins;
    private final PluginIndexService index;
    private final AuditLogService audit;
    private final RequestIdAccessor requestId;
    private final Clock clock;

    public PluginVisibilityAppService(NamespaceRepository namespaces, PluginRepository plugins,
                                      PluginIndexService index, AuditLogService audit,
                                      RequestIdAccessor requestId, Clock clock) {
        this.namespaces = namespaces;
        this.plugins = plugins;
        this.index = index;
        this.audit = audit;
        this.requestId = requestId;
        this.clock = clock;
    }

    @Transactional
    public void narrow(String namespace, String slug, PluginVisibility requested, String reasonCode,
                       PluginVisibilityActor actor, AuditRequestContext context) {
        Plugin plugin = namespaces.findBySlug(namespace).map(Namespace::getId)
                .flatMap(id -> plugins.findLockedPublishedByNamespaceIdAndSlug(id, slug).stream().findFirst())
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        PluginVisibility previous = plugin.getVisibility();
        if (PluginVisibilityChange.narrow(plugin, requested, actor)) {
            plugin.touch(clock.instant());
            index.markDirty();
            String detail = AuditDetail.builder().put("previous", previous)
                    .put("requested", requested).put("reasonCode", reasonCode).build();
            audit.record(actor.id(), "PLUGIN_VISIBILITY_CHANGED", "PLUGIN", plugin.getId(),
                    requestId.current(), context.clientIp(), context.userAgent(), detail);
        }
    }
}
