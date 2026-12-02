package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.audit.AuditDetail;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityChange;
import com.iflytek.dshhub.domain.plugin.PluginRepository;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityActor;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.AuditRequestContext;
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
                .flatMap(id -> plugins.findLockedListedByNamespaceIdAndSlug(id, slug).stream().findFirst())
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
