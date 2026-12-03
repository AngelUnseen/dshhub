package com.scb.dshhub.service.plugin;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceService;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.repository.PluginPageQueryRepository;
import com.scb.dshhub.search.SearchQuery;
import com.scb.dshhub.search.SearchQueryService;
import com.scb.dshhub.search.SearchResult;
import com.scb.dshhub.search.SearchVisibilityScope;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Resolves the search scope, then projects ordered search hits into plugin summaries. */
@Service
public class PluginSearchAppService {
    private static final Set<String> SUPPORTED_SORTS = Set.of("newest", "name", "copyCount");

    private final SearchQueryService searchQueryService;
    private final NamespaceService namespaceService;
    private final RbacService rbacService;
    private final PluginPageQueryRepository pages;
    private final PluginNamespaceContexts namespaceContexts;

    public PluginSearchAppService(@Qualifier("postgresPluginFullTextQueryService") SearchQueryService searchQueryService,
                                  NamespaceService namespaceService, RbacService rbacService,
                                  PluginPageQueryRepository pages, PluginNamespaceContexts namespaceContexts) {
        this.searchQueryService = searchQueryService;
        this.namespaceService = namespaceService;
        this.rbacService = rbacService;
        this.pages = pages;
        this.namespaceContexts = namespaceContexts;
    }

    public record SearchResponse(
            List<PluginSummaryResponse> items,
            long total,
            int page,
            int size
    ) {}

    @Transactional(readOnly = true)
    public SearchResponse search(String keyword, String namespaceSlug, String sortBy, int page, int size,
                                 List<String> labelSlugs, String userId, Map<Long, NamespaceRole> userNsRoles,
                                 boolean includeLabels) {
        Namespace namespace = resolveNamespace(namespaceSlug, userId, userNsRoles);
        SearchVisibilityScope scope = buildVisibilityScope(userId, userNsRoles);
        return searchVisiblePlugins(keyword, namespace, sortBy != null ? sortBy : "newest", page, size, labelSlugs, scope, includeLabels);
    }

    private Namespace resolveNamespace(String namespaceSlug, String userId, Map<Long, NamespaceRole> roles) {
        if (namespaceSlug == null || namespaceSlug.isBlank()) {
            return null;
        }
        return namespaceService.getNamespaceBySlugForRead(namespaceSlug.trim(), userId, roles);
    }

    private SearchVisibilityScope buildVisibilityScope(String userId, Map<Long, NamespaceRole> roles) {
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
                                                List<String> labelSlugs, SearchVisibilityScope scope,
                                                boolean includeLabels) {
        SearchResult result = searchQueryService.search(new SearchQuery(
                keyword, namespaceId, scope, sortBy, page, size, normalizeLabelSlugs(labelSlugs)));
        List<PluginSummaryResponse> items = mapVisiblePluginSummaries(result, namespaceId, scope, includeLabels);
        return new SearchResponse(items, result.total(), result.page(), result.size());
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

    private List<PluginSummaryResponse> mapVisiblePluginSummaries(SearchResult result, Long namespaceId,
                                                                  SearchVisibilityScope scope, boolean includeLabels) {
        var actor = new PluginVisibilityActor(scope.userId(), scope.memberNamespaceIds(),
                scope.adminNamespaceIds(), scope.platformWideAccess());
        var managedNamespace = namespaceId != null && scope.memberNamespaceIds().contains(namespaceId)
                ? namespaceContexts.contextOf(namespace) : null;
        return pages.loadSearchCards(result.ids(), result.total(), includeLabels, actor, namespaceId,
                managedNamespace).items();
    }
}
