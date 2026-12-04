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
    private final NamespaceRepository namespaces;
    private final PluginRepository plugins;
    private final PluginLabelService labels;
    private final PluginIndexService index;
    private final AuditLogService audit;
    private final RequestIdAccessor requestId;
    private final Clock clock;

    public PluginLabelAppService(NamespaceRepository namespaces, PluginRepository plugins,
                                 PluginLabelService labels, PluginIndexService index,
                                 AuditLogService audit, RequestIdAccessor requestId, Clock clock) {
        this.namespaces = namespaces;
        this.plugins = plugins;
        this.labels = labels;
        this.index = index;
        this.audit = audit;
        this.requestId = requestId;
        this.clock = clock;
    }

    @Transactional
    public void change(String namespace, String slug, String labelSlug, PluginVisibilityActor actor,
                       boolean attach, AuditRequestContext context) {
        Plugin plugin = namespaces.findBySlug(namespace).map(Namespace::getId)
                .flatMap(id -> plugins.findLockedPublishedByNamespaceIdAndSlug(id, slug).stream().findFirst())
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        if (labels.change(plugin, labelSlug, actor, attach)) {
            plugin.touch(clock.instant());
            index.markDirty();
            audit.record(actor.id(), attach ? "PLUGIN_LABEL_ATTACH" : "PLUGIN_LABEL_DETACH",
                    "PLUGIN", plugin.getId(), requestId.current(), context.clientIp(),
                    context.userAgent(), AuditDetail.of("labelSlug", labelSlug));
        }
    }

}
