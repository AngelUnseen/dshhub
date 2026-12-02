package com.iflytek.dshhub.repository;

import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginLabelService;
import com.iflytek.dshhub.domain.plugin.PluginNamespaceContext;
import com.iflytek.dshhub.domain.plugin.PluginScanVerdict;
import com.iflytek.dshhub.domain.plugin.PluginStatus;
import com.iflytek.dshhub.domain.plugin.PluginVersion;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityActor;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityPolicy;
import com.iflytek.dshhub.domain.plugin.VisibilityDecision;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.service.plugin.PluginIndexService;
import com.iflytek.dshhub.service.plugin.PluginNamespaceContexts;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class NamespacePluginQueryRepository {
    private final EntityManager entities;
    private final NamespaceRepository namespaces;
    private final PluginNamespaceContexts contexts;
    private final PluginVersionRepository versions;
    private final PluginIndexService index;

    public enum IndexStatus {
        listed, pending, privateNamespace, notPublic, redLine, noListedVersion
    }

    public record NamespacePluginRow(String slug, String packageName, String title, PluginStatus status,
                      PluginVisibility visibility, String statusKey, String noticeKey, IndexStatus indexStatus,
                      boolean canManageVisibility, boolean driftHit) {}

    public NamespacePluginQueryRepository(EntityManager entities, NamespaceRepository namespaces,
                                          PluginNamespaceContexts contexts, PluginVersionRepository versions,
                                          PluginIndexService index) {
        this.entities = entities;
        this.namespaces = namespaces;
        this.contexts = contexts;
        this.versions = versions;
        this.index = index;
    }

    @Transactional(readOnly = true)
    public List<NamespacePluginRow> load(String slug, String label, PluginVisibilityActor actor) {
        var namespace = namespaces.findBySlug(slug)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        var context = contexts.contextOf(namespace);
        if (!actor.isMemberOf(context)) {
            throw new PluginApiException("PLUGIN_AUTH_NO_PERMISSION", "plugin.error.noPermission");
        }
        String jpql = "select p from Plugin p where p.namespaceId = :namespaceId and p.nameReleasedAt is null";
        if (label != null && !label.isBlank()) {
            jpql += " and exists (select l.id from PluginLabel l, LabelDefinition d"
                    + " where l.pluginId = p.id and l.labelId = d.id and d.slug = :label"
                    + " and d.visibleInFilter = true)";
        }
        var query = entities.createQuery(jpql + " order by p.updatedAt desc, p.id desc", Plugin.class)
                .setParameter("namespaceId", namespace.getId());
        if (label != null && !label.isBlank()) {
            query.setParameter("label", label);
        }
        List<Plugin> plugins = query.getResultList().stream()
                .filter(plugin -> PluginVisibilityPolicy.evaluate(plugin, context, actor).canView())
                .toList();
        if (plugins.isEmpty()) {
            return List.of();
        }
        List<Long> pluginIds = plugins.stream().map(Plugin::getId).toList();
        List<PluginVersion> listedVersions = versions.findListedByPluginIdIn(pluginIds);
        Set<Long> listed = listedVersions.stream().map(PluginVersion::getPluginId).collect(Collectors.toSet());
        Set<Long> waivedVersionIds = listedVersions.stream().filter(PluginVersion::isScanWaived)
                .map(PluginVersion::getId).collect(Collectors.toSet());
        Set<Long> drifted = loadDriftedPluginIds(pluginIds);
        var state = index.state();
        return plugins.stream().map(plugin -> {
            var visibility = PluginVisibilityPolicy.evaluate(plugin, context, actor);
            return new NamespacePluginRow(plugin.getSlug(), plugin.getPackageName(), plugin.getTitleZh(), plugin.getStatus(),
                    plugin.getVisibility(), visibility.statusKey(), visibility.noticeKey(),
                    indexStatus(plugin, context, visibility, listed, waivedVersionIds.contains(plugin.getLatestVersionId()), state),
                    plugin.getStatus() == PluginStatus.LISTED && PluginLabelService.canManage(plugin, actor),
                    drifted.contains(plugin.getId()));
        }).toList();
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
                                            boolean latestWaived, PluginIndexService.IndexStateView state) {
        if (!visibility.inIndex()) {
            return context.isPublic() ? IndexStatus.notPublic : IndexStatus.privateNamespace;
        }
        if (plugin.getLatestScanVerdict() == PluginScanVerdict.RED && !latestWaived) {
            return IndexStatus.redLine;
        }
        if (plugin.getStatus() != PluginStatus.LISTED || !listed.contains(plugin.getId())) {
            return IndexStatus.noListedVersion;
        }
        return state.lastBuiltAt() == null || (state.dirty() && plugin.getUpdatedAt().isAfter(state.lastBuiltAt()))
                ? IndexStatus.pending : IndexStatus.listed;
    }
}
