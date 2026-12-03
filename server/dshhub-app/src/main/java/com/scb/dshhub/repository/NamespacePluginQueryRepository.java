package com.scb.dshhub.repository;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.service.PluginLabelService;
import com.scb.dshhub.domain.plugin.service.PluginNamespaceContext;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import com.scb.dshhub.domain.plugin.service.VisibilityDecision;
import com.scb.dshhub.dto.PluginSummaryResponse.IndexStatus;
import com.scb.dshhub.dto.PluginSummaryResponse.Management;
import com.scb.dshhub.service.plugin.PluginIndexService;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;

@Repository
public class NamespacePluginQueryRepository {
    private final EntityManager entities;
    private final PluginIndexService index;

    public NamespacePluginQueryRepository(EntityManager entities, PluginIndexService index) {
        this.entities = entities;
        this.index = index;
    }

    public Map<Long, Management> managementByPlugin(List<Plugin> plugins, PluginNamespaceContext context,
                                             PluginVisibilityActor actor, Set<Long> listed) {
        if (plugins.isEmpty()) {
            return Map.of();
        }
        Set<Long> drifted = loadDriftedPluginIds(plugins.stream().map(Plugin::getId).toList());
        var state = index.state();
        return plugins.stream().collect(Collectors.toMap(Plugin::getId, plugin -> {
            var visibility = PluginVisibilityPolicy.evaluate(plugin, context, actor);
            return new Management(plugin.getStatus(), indexStatus(plugin, context, visibility, listed, state),
                    plugin.getStatus() == PluginStatus.LISTED && PluginLabelService.canManage(plugin, actor),
                    drifted.contains(plugin.getId()));
        }));
    }

    private Set<Long> loadDriftedPluginIds(List<Long> pluginIds) {
        return Set.copyOf(entities.createQuery("""
                select distinct v.pluginId from PluginVersion v, PluginScanReport latest, PluginScanReport prior
                where v.pluginId in :pluginIds and latest.pluginVersionId = v.id
                  and prior.pluginVersionId = v.id
                  and latest.verdict = 'red' and prior.verdict = 'clear'
                  and latest.toolVersion <> prior.toolVersion
                  and latest.id = (select max(r.id) from PluginScanReport r
                                    where r.pluginVersionId = v.id and r.status = 'SUCCESS')
                  and prior.id = (select max(r.id) from PluginScanReport r
                                  where r.pluginVersionId = v.id and r.status = 'SUCCESS' and r.id < latest.id)
                """, Long.class).setParameter("pluginIds", pluginIds).getResultList());
    }

    private static IndexStatus indexStatus(Plugin plugin, PluginNamespaceContext context,
                                            VisibilityDecision visibility, Set<Long> listed,
                                            PluginIndexService.IndexStateView state) {
        if (!visibility.inIndex()) {
            return context.isPublic() ? IndexStatus.notPublic : IndexStatus.privateNamespace;
        }
        if (plugin.getLatestScanVerdict() == PluginScanVerdict.RED) {
            return IndexStatus.redLine;
        }
        if (plugin.getStatus() != PluginStatus.LISTED || !listed.contains(plugin.getId())) {
            return IndexStatus.noListedVersion;
        }
        return state.lastBuiltAt() == null || (state.dirty() && plugin.getUpdatedAt().isAfter(state.lastBuiltAt()))
                ? IndexStatus.pending : IndexStatus.listed;
    }
}
