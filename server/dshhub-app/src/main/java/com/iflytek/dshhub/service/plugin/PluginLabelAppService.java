package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.audit.AuditDetail;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginLabelService;
import com.iflytek.dshhub.domain.plugin.PluginRepository;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityActor;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.AuditRequestContext;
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
                .flatMap(id -> plugins.findLockedListedByNamespaceIdAndSlug(id, slug).stream().findFirst())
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
