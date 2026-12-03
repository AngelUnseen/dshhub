package com.scb.dshhub.repository;

import static com.scb.dshhub.repository.PluginPageSelection.clampSize;
import static com.scb.dshhub.repository.PluginPageSelection.filterByKeyword;
import static com.scb.dshhub.repository.PluginPageSelection.slice;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import com.scb.dshhub.search.SearchQuery;
import com.scb.dshhub.search.SearchQueryService;
import com.scb.dshhub.search.SearchResult;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** PostgreSQL adapter querying live plugin data and applying visibility before pagination. */
@Service
@Qualifier("pluginSearch")
public class PostgresPluginSearchQueryService implements SearchQueryService {
    private static final int DEFAULT_MARKET_PAGE_SIZE = 20;

    /**
     * 市场候选集：结构条件与索引收录前置条件逐字一致（状态 / 下架 / 释放包名）。
     *
     * <p>可见性与空间公开性由 {@link PluginVisibilityPolicy} 在分页前裁决。
     */
    static final String MARKET_CANDIDATE_JPQL =
            "select p from Plugin p"
                    + " where p.status = com.scb.dshhub.domain.plugin.PluginStatus.LISTED"
                    + " and p.removedAt is null"
                    + " and p.nameReleasedAt is null";

    private static final String MARKET_LABEL_CONDITION =
            " and exists (select l.id from PluginLabel l, LabelDefinition d"
            + " where l.pluginId = p.id and l.labelId = d.id and lower(d.slug) in :labels"
            + " and d.visibleInFilter = true)";

    private final EntityManager entityManager;
    private final NamespaceRepository namespaces;
    private final PluginVersionRepository versions;
    private final PluginNamespaceContexts namespaceContexts;

    public PostgresPluginSearchQueryService(EntityManager entityManager, NamespaceRepository namespaces,
                                            PluginVersionRepository versions, PluginNamespaceContexts namespaceContexts) {
        this.entityManager = entityManager;
        this.namespaces = namespaces;
        this.versions = versions;
        this.namespaceContexts = namespaceContexts;
    }

    @Override
    public SearchResult search(SearchQuery query) {
        List<Plugin> candidates = loadSearchCandidates(query.labelSlugs(), query.namespaceId(), isManagedSearch(query));
        return match(candidates, namespacesById(candidates), query);
    }

    SearchResult match(List<Plugin> candidates, Map<Long, Namespace> namespacesById, SearchQuery query) {
        int size = clampSize(query.size(), DEFAULT_MARKET_PAGE_SIZE);
        int page = Math.max(query.page(), 0);
        var scope = query.visibilityScope();
        boolean managed = isManagedSearch(query);
        var actor = new PluginVisibilityActor(scope.userId(), scope.memberNamespaceIds(),
                scope.adminNamespaceIds(), scope.platformWideAccess());
        List<Plugin> visible = new ArrayList<>();
        for (Plugin plugin : candidates) {
            Namespace namespace = namespacesById.get(plugin.getNamespaceId());
            if (namespace == null || (query.namespaceId() != null && !query.namespaceId().equals(namespace.getId()))) {
                continue;
            }
            var visibility = PluginVisibilityPolicy.evaluate(plugin, namespaceContexts.contextOf(namespace), actor);
            if (managed ? visibility.canView() : visibility.inIndex()) {
                visible.add(plugin);
            }
        }

        List<Plugin> ordered = new ArrayList<>(filterByKeyword(visible, query.keyword()));
        String sort = query.sortBy() == null ? "newest" : query.sortBy();
        Map<Long, List<PluginVersion>> versionsByPlugin = new LinkedHashMap<>();
        if (!"name".equals(sort) && !"copyCount".equals(sort) && !ordered.isEmpty()) {
            List<Long> ids = ordered.stream().map(Plugin::getId).toList();
            for (PluginVersion version : versions.findListedByPluginIdIn(ids)) {
                versionsByPlugin.computeIfAbsent(version.getPluginId(), key -> new ArrayList<>()).add(version);
            }
        }
        ordered.sort(marketComparator(sort, versionsByPlugin));
        List<Long> ids = slice(ordered, page, size).stream().map(Plugin::getId).toList();
        return new SearchResult(ids, ordered.size(), page, size);
    }

    private boolean isManagedSearch(SearchQuery query) {
        return query.namespaceId() != null && query.visibilityScope().userId() != null
                && query.visibilityScope().memberNamespaceIds().contains(query.namespaceId());
    }

    private List<Plugin> loadSearchCandidates(List<String> labels, Long namespaceId, boolean managed) {
        String conditions = managed
                ? "select p from Plugin p where p.nameReleasedAt is null"
                : MARKET_CANDIDATE_JPQL;
        if (namespaceId != null) {
            conditions += " and p.namespaceId = :namespaceId";
        }
        var labelSlugs = labels == null ? List.<String>of() : labels;
        String labelCondition = labelSlugs.isEmpty() ? "" : MARKET_LABEL_CONDITION;
        var query = entityManager.createQuery(conditions + labelCondition + " order by p.id", Plugin.class);
        if (namespaceId != null) {
            query.setParameter("namespaceId", namespaceId);
        }
        if (!labelSlugs.isEmpty()) {
            query.setParameter("labels", labelSlugs);
        }
        return query.getResultList();
    }

    private Map<Long, Namespace> namespacesById(List<Plugin> plugins) {
        if (plugins.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = plugins.stream().map(Plugin::getNamespaceId).distinct().toList();
        Map<Long, Namespace> result = new LinkedHashMap<>();
        for (Namespace namespace : namespaces.findByIdIn(ids)) {
            result.put(namespace.getId(), namespace);
        }
        return result;
    }

    private Comparator<Plugin> marketComparator(String sort,
                                                Map<Long, List<PluginVersion>> versionsByPlugin) {
        Comparator<Plugin> byId = Comparator.comparing(Plugin::getId);
        return switch (sort) {
            case "copyCount" -> Comparator
                    .comparingLong(Plugin::getPromptCopyCount).reversed()
                    .thenComparing(byId);
            case "name" -> Comparator
                    .comparing(PostgresPluginSearchQueryService::sortName, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(byId);
            default -> Comparator
                    .comparing((Plugin plugin) -> latestPublishTimestamp(versionsByPlugin.get(plugin.getId())),
                            Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(Plugin::getUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(byId.reversed());
        };
    }

    /** 最新一次上架时间（Unix 秒，与 {@code PluginVersion#getPublishTimestamp} 同单位）。 */
    private Long latestPublishTimestamp(List<PluginVersion> listedVersions) {
        if (listedVersions == null || listedVersions.isEmpty()) {
            return null;
        }
        return listedVersions.stream()
                .map(PluginVersion::getPublishTimestamp)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(null);
    }

    private static String sortName(Plugin plugin) {
        return firstNonBlank(plugin.getTitleZh(), firstNonBlank(plugin.getTitleEn(),
                plugin.getPackageName()));
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first.trim();
        }
        return second == null || second.isBlank() ? null : second.trim();
    }
}
