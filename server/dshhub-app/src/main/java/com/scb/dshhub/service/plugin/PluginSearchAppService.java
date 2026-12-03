package com.scb.dshhub.service.plugin;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceService;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.service.SkillLifecycleProjectionService;
import com.scb.dshhub.domain.user.UserAccount;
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
import java.util.function.Function;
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
        Long namespaceId = resolveNamespaceId(namespaceSlug, userId, userNsRoles);
        SearchVisibilityScope scope = buildVisibilityScope(userId, userNsRoles);
        return searchVisiblePlugins(keyword, namespaceId, sortBy != null ? sortBy : "newest", page, size, labelSlugs, scope, includeLabels);
    }

    private Long resolveNamespaceId(String namespaceSlug, String userId, Map<Long, NamespaceRole> userNsRoles) {
        if (namespaceSlug == null || namespaceSlug.isBlank()) {
            return null;
        }
        return namespaceService.getNamespaceBySlugForRead(namespaceSlug, userId, userNsRoles != null ? userNsRoles : Map.of()).getId();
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
        List<PluginSummaryResponse> pageItems = mapVisiblePluginSummaries(result.ids(), scope.userId());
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

    private List<PluginSummaryResponse> mapVisiblePluginSummaries(List<Long> pluginIds, String userId) {
        if (pluginIds.isEmpty()) {
            return List.of();
        }

        List<Skill> matchedSkills = skillRepository.findByIdIn(pluginIds);
        Map<Long, Skill> skillsById = matchedSkills.stream()
                .collect(Collectors.toMap(Skill::getId, Function.identity()));

        List<Long> namespaceIds = matchedSkills.stream()
                .map(Skill::getNamespaceId)
                .distinct()
                .toList();
        Map<Long, Namespace> namespacesById = namespaceIds.isEmpty()
                ? Map.of()
                : namespaceRepository.findByIdIn(namespaceIds).stream()
                .collect(Collectors.toMap(Namespace::getId, Function.identity()));
        Map<Long, String> namespaceSlugsById = namespacesById.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().getSlug()));
        Map<String, UserAccount> ownersById = userAccountRepository == null
                ? Map.of()
                : userAccountRepository.findByIdIn(matchedSkills.stream().map(Skill::getOwnerId).distinct().toList())
                .stream().collect(Collectors.toMap(UserAccount::getId, Function.identity()));
        Map<Long, SkillLifecycleProjectionService.Projection> projectionsBySkillId =
                skillLifecycleProjectionService.projectPublishedSummaries(matchedSkills);

        return skillIds.stream()
                .map(skillsById::get)
                .filter(java.util.Objects::nonNull)
                .map(skill -> toSummaryResponse(
                        skill,
                        namespaceSlugsById,
                        ownersById,
                        projectionsBySkillId.get(skill.getId()),
                        userId
                ))
                .toList();
    }
}
