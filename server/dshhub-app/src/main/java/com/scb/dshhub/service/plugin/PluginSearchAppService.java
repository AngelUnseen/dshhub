package com.scb.dshhub.service.plugin;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceService;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.service.PluginNamespaceContext;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.repository.NamespacePluginQueryRepository;
import com.scb.dshhub.search.SearchQuery;
import com.scb.dshhub.search.SearchQueryService;
import com.scb.dshhub.search.SearchResult;
import com.scb.dshhub.search.SearchVisibilityScope;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Resolves the search scope, then projects ordered search hits into plugin summaries. */
@Service
public class PluginSearchAppService {
    private final SearchQueryService searchQueryService;
    private final NamespaceService namespaceService;
    private final RbacService rbacService;
    private final PluginRepository pluginRepository;
    private final NamespaceRepository namespaceRepository;
    private final PluginVersionRepository versionRepository;
    private final NamespacePluginQueryRepository managementQuery;
    private final PluginQueryService pluginQueryService;
    private final PluginNamespaceContexts namespaceContexts;
    private final PluginOwnerDisplayNames ownerDisplayNames;

    public PluginSearchAppService(@Qualifier("postgresPluginFullTextQueryService") SearchQueryService searchQueryService,
                                  NamespaceService namespaceService, RbacService rbacService,
                                  PluginRepository pluginRepository, NamespaceRepository namespaceRepository,
                                  PluginVersionRepository versionRepository, NamespacePluginQueryRepository managementQuery,
                                  PluginQueryService pluginQueryService, PluginNamespaceContexts namespaceContexts,
                                  PluginOwnerDisplayNames ownerDisplayNames) {
        this.searchQueryService = searchQueryService;
        this.namespaceService = namespaceService;
        this.rbacService = rbacService;
        this.pluginRepository = pluginRepository;
        this.namespaceRepository = namespaceRepository;
        this.versionRepository = versionRepository;
        this.managementQuery = managementQuery;
        this.pluginQueryService = pluginQueryService;
        this.namespaceContexts = namespaceContexts;
        this.ownerDisplayNames = ownerDisplayNames;
    }

    public record SearchResponse(
            List<PluginSummaryResponse> items,
            long total,
            int page,
            int size
    ) {}

    @Transactional(readOnly = true)
    public SearchResponse search(String keyword, String namespaceSlug, String sortBy, int page, int size,
                                 List<String> labelSlugs, String userId, Map<Long, NamespaceRole> userNsRoles) {
        Long namespaceId = resolveNamespaceId(namespaceSlug, userId, userNsRoles);
        SearchVisibilityScope scope = buildVisibilityScope(userId, userNsRoles);
        return searchVisiblePlugins(keyword, namespaceId, sortBy != null ? sortBy : "newest", page, size, labelSlugs, scope);
    }

    private Long resolveNamespaceId(String namespaceSlug, String userId, Map<Long, NamespaceRole> userNsRoles) {
        if (namespaceSlug == null || namespaceSlug.isBlank()) {
            return null;
        }
        return namespaceService.getNamespaceBySlugForRead(namespaceSlug, userId, userNsRoles != null ? userNsRoles : Map.of()).getId();
    }

    private SearchVisibilityScope buildVisibilityScope(String userId, Map<Long, NamespaceRole> roles) {
        roles = roles == null ? Map.of() : roles;
        if (userId == null) {
            return SearchVisibilityScope.anonymous();
        }
        Set<Long> adminNamespaceIds = roles.entrySet().stream()
                .filter(entry -> entry.getValue() == NamespaceRole.ADMIN || entry.getValue() == NamespaceRole.OWNER)
                .map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
        return new SearchVisibilityScope(userId, Set.copyOf(roles.keySet()), adminNamespaceIds,
                rbacService.getUserRoleCodes(userId).contains("SUPER_ADMIN"));
    }

    private SearchResponse searchVisiblePlugins(String keyword, Long namespaceId, String sortBy, int page, int size,
                                                List<String> labelSlugs, SearchVisibilityScope scope) {
        SearchResult result = searchQueryService.search(new SearchQuery(
                keyword, namespaceId, scope, sortBy, page, size, normalizeLabelSlugs(labelSlugs)));
        List<PluginSummaryResponse> pageItems = mapVisiblePluginSummaries(result.ids(), namespaceId, scope);
        return new SearchResponse(pageItems, result.total(), page, size);
    }

    private List<String> normalizeLabelSlugs(List<String> labels) {
        if (labels == null || labels.isEmpty()) {
            return List.of();
        }
        return labels.stream()
                .filter(label -> label != null && !label.isBlank())
                .map(label -> label.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
    }

    private List<PluginSummaryResponse> mapVisiblePluginSummaries(
            List<Long> pluginIds, Long namespaceId, SearchVisibilityScope scope) {
        if (pluginIds.isEmpty()) {
            return List.of();
        }

        List<Plugin> matchedPlugins = pluginRepository.findByIdIn(pluginIds);
        Map<Long, Plugin> pluginsById = matchedPlugins.stream()
                .collect(Collectors.toMap(Plugin::getId, Function.identity()));
        List<Long> namespaceIds = matchedPlugins.stream().map(Plugin::getNamespaceId).distinct().toList();
        Map<Long, Namespace> namespacesById = namespaceIds.isEmpty() ? Map.of()
                : namespaceRepository.findByIdIn(namespaceIds).stream()
                        .collect(Collectors.toMap(Namespace::getId, Function.identity()));

        Map<Long, List<PluginVersion>> versionsByPluginId = versionRepository.findPublishedByPluginIdIn(pluginIds).stream()
                .collect(Collectors.groupingBy(PluginVersion::getPluginId));
        Comparator<PluginVersion> latestFirst = Comparator
                .comparing(PluginVersion::getPublishTimestamp, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(PluginVersion::getId, Comparator.reverseOrder());
        versionsByPluginId.values().forEach(versions -> versions.sort(latestFirst));

        var actor = new PluginVisibilityActor(scope.userId(), scope.memberNamespaceIds(),
                scope.adminNamespaceIds(), scope.platformWideAccess());
        Namespace managedNamespace = namespaceId != null && scope.memberNamespaceIds().contains(namespaceId)
                ? namespacesById.get(namespaceId) : null;
        PluginNamespaceContext managedContext = managedNamespace == null ? null
                : namespaceContexts.contextOf(managedNamespace);
        List<Plugin> pagePlugins = pluginIds.stream().map(pluginsById::get).filter(Objects::nonNull)
                .filter(plugin -> !plugin.isHidden())
                .filter(plugin -> namespacesById.containsKey(plugin.getNamespaceId()))
                .filter(plugin -> namespaceId == null || namespaceId.equals(plugin.getNamespaceId()))
                .filter(plugin -> {
                    var decision = PluginVisibilityPolicy.evaluate(plugin,
                            namespaceContexts.contextOf(namespacesById.get(plugin.getNamespaceId())), actor);
                    return managedContext == null
                            ? plugin.isPublished() && decision.inIndex()
                            : decision.canView();
                }).toList();
        Map<Long, PluginSummaryResponse.Management> managementByPluginId = managedContext == null ? Map.of()
                : managementQuery.managementByPlugin(pagePlugins, managedContext, actor, versionsByPluginId.keySet());
        Map<String, String> ownerNames = ownerDisplayNames.resolve(
                pagePlugins.stream().map(Plugin::getOwnerId).toList());

        return pagePlugins.stream().map(plugin -> toSummaryResponse(plugin,
                namespacesById.get(plugin.getNamespaceId()), versionsByPluginId.getOrDefault(plugin.getId(), List.of()),
                actor, managementByPluginId.get(plugin.getId()), ownerNames)).toList();
    }

    private PluginSummaryResponse toSummaryResponse(Plugin plugin, Namespace namespace,
            List<PluginVersion> versions, PluginVisibilityActor actor, PluginSummaryResponse.Management management,
            Map<String, String> ownerNames) {
        var context = namespaceContexts.contextOf(namespace);
        var decision = PluginVisibilityPolicy.evaluate(plugin, context, actor);
        PluginVersion published = versions.isEmpty() ? null : versions.getFirst();
        var publishedVersion = published == null ? null : new PluginSummaryResponse.PublishedVersion(
                published.getId(), published.getVersion(), published.getStatus(), published.getPublishTimestamp());
        return new PluginSummaryResponse(plugin.getId(), namespace.getSlug(), plugin.getSlug(), plugin.getPackageName(),
                blankToNull(plugin.getDisplayName()), blankToNull(plugin.getSummary()),
                pluginQueryService.iconUrl(plugin.getIconKey()),
                firstNonBlank(ownerNames.get(plugin.getOwnerId()), namespace.getDisplayName()),
                publishedVersion == null ? null : publishedVersion.version(), plugin.getStatus(), publishedVersion,
                plugin.getPromptCopyCount(), plugin.getVisibility().name(), context.isPublic(),
                decision.statusKey(), decision.noticeKey(), null, management);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first.trim();
        }
        return second == null || second.isBlank() ? null : second.trim();
    }
}
