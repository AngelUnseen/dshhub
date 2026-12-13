package com.scb.dshhub.service;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceService;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillRepository;
import com.scb.dshhub.domain.skill.SkillVisibility;
import com.scb.dshhub.domain.skill.SkillVisibilityChecker;
import com.scb.dshhub.domain.skill.service.SkillLifecycleProjectionService;
import com.scb.dshhub.domain.user.UserAccount;
import com.scb.dshhub.domain.user.UserAccountRepository;
import com.scb.dshhub.dto.SkillLifecycleVersionResponse;
import com.scb.dshhub.dto.SkillSummaryResponse;
import com.scb.dshhub.search.SearchQuery;
import com.scb.dshhub.search.SearchQueryService;
import com.scb.dshhub.search.SearchResult;
import com.scb.dshhub.search.SearchVisibilityScope;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/**
 * Application service that assembles discovery responses from search matches.
 *
 * <p>{@link com.scb.dshhub.search.SearchQueryService} remains the match
 * engine, while this service enriches matched ids into API-facing summaries.
 * Authoritative getPluginDetail, version, and file reads remain in
 * {@link com.scb.dshhub.domain.skill.service.SkillQueryService}.
 */
@Service
public class SkillSearchAppService {

    private final SearchQueryService searchQueryService;
    private final SkillRepository skillRepository;
    private final NamespaceRepository namespaceRepository;
    private final NamespaceService namespaceService;
    private final SkillLifecycleProjectionService skillLifecycleProjectionService;
    private final ComplianceSnapshotProjectionService complianceSnapshotProjectionService;
    private final RbacService rbacService;
    private final UserAccountRepository userAccountRepository;
    private final SkillSuiteMembershipProjectionService suiteMembershipProjection;

    public SkillSearchAppService(
            SearchQueryService searchQueryService,
            SkillRepository skillRepository,
            NamespaceRepository namespaceRepository,
            NamespaceService namespaceService,
            SkillLifecycleProjectionService skillLifecycleProjectionService,
            RbacService rbacService) {
        this(
                searchQueryService,
                skillRepository,
                namespaceRepository,
                namespaceService,
                skillLifecycleProjectionService,
                new ComplianceSnapshotProjectionService(new com.fasterxml.jackson.databind.ObjectMapper()),
                rbacService,
                null
        );
    }

    public SkillSearchAppService(
            SearchQueryService searchQueryService,
            SkillRepository skillRepository,
            NamespaceRepository namespaceRepository,
            NamespaceService namespaceService,
            SkillLifecycleProjectionService skillLifecycleProjectionService,
            ComplianceSnapshotProjectionService complianceSnapshotProjectionService,
            RbacService rbacService,
            UserAccountRepository userAccountRepository) {
        this(searchQueryService, skillRepository, namespaceRepository, namespaceService,
                skillLifecycleProjectionService, complianceSnapshotProjectionService, rbacService,
                userAccountRepository, null);
    }

    @Autowired
    public SkillSearchAppService(
            @Qualifier("postgresSkillFullTextQueryService") SearchQueryService searchQueryService,
            SkillRepository skillRepository,
            NamespaceRepository namespaceRepository,
            NamespaceService namespaceService,
            SkillLifecycleProjectionService skillLifecycleProjectionService,
            ComplianceSnapshotProjectionService complianceSnapshotProjectionService,
            RbacService rbacService,
            UserAccountRepository userAccountRepository,
            SkillSuiteMembershipProjectionService suiteMembershipProjection) {
        this.suiteMembershipProjection = suiteMembershipProjection;
        this.searchQueryService = searchQueryService;
        this.skillRepository = skillRepository;
        this.namespaceRepository = namespaceRepository;
        this.namespaceService = namespaceService;
        this.skillLifecycleProjectionService = skillLifecycleProjectionService;
        this.complianceSnapshotProjectionService = complianceSnapshotProjectionService;
        this.rbacService = rbacService;
        this.userAccountRepository = userAccountRepository;
    }

    public record SearchResponse(
            List<SkillSummaryResponse> items,
            long total,
            int page,
            int size
    ) {}

    public SearchResponse search(
            String keyword,
            String namespaceSlug,
            String sortBy,
            int page,
            int size,
            String userId,
            Map<Long, NamespaceRole> userNsRoles) {
        return search(keyword, namespaceSlug, sortBy, page, size, List.of(), userId, userNsRoles);
    }

    public SearchResponse search(
            String keyword, String namespaceSlug, String sortBy, int page, int size,
            List<String> labelSlugs, String userId, Map<Long, NamespaceRole> userNsRoles) {
        Long namespaceId = resolveNamespaceId(namespaceSlug, userId, userNsRoles);
        Set<String> platformRoles = platformRolesOf(userId);
        SearchVisibilityScope scope = buildVisibilityScope(userId, userNsRoles, platformRoles);
        return searchVisibleSkills(keyword, namespaceId, sortBy != null ? sortBy : "newest", page, size, labelSlugs,
                scope, false, SkillVisibilityChecker.isPlatformReviewer(platformRoles));
    }

    public SearchResponse searchInstallableLatest(
            String keyword,
            String namespaceSlug,
            String sortBy,
            int page,
            int size,
            String userId,
            Map<Long, NamespaceRole> userNsRoles) {
        Long namespaceId = resolveNamespaceId(namespaceSlug, userId, userNsRoles);
        Set<String> platformRoles = platformRolesOf(userId);
        SearchVisibilityScope scope = buildVisibilityScope(userId, userNsRoles, platformRoles);
        // 安装链路只认已上架的 latest，未上架一律不参与，审核身份也不放宽。
        return searchVisibleSkills(keyword, namespaceId, sortBy != null ? sortBy : "newest", page, size, List.of(),
                scope, true, false);
    }

    private Long resolveNamespaceId(String namespaceSlug, String userId, Map<Long, NamespaceRole> userNsRoles) {
        if (namespaceSlug == null || namespaceSlug.isBlank()) {
            return null;
        }
        return namespaceService.getNamespaceBySlugForRead(namespaceSlug, userId, userNsRoles != null ? userNsRoles : Map.of()).getId();
    }

    private Set<String> platformRolesOf(String userId) {
        return userId == null ? Set.of() : rbacService.getUserRoleCodes(userId);
    }

    private SearchVisibilityScope buildVisibilityScope(String userId, Map<Long, NamespaceRole> userNsRoles,
                                                       Set<String> platformRoles) {
        if (userId == null) {
            return SearchVisibilityScope.anonymous();
        }

        Map<Long, NamespaceRole> normalizedRoles = userNsRoles != null ? userNsRoles : Map.of();
        Set<Long> memberNamespaceIds = normalizedRoles.keySet();
        Set<Long> adminNamespaceIds = normalizedRoles.entrySet().stream()
                .filter(e -> e.getValue() == NamespaceRole.ADMIN)
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toSet());
        adminNamespaceIds.addAll(normalizedRoles.entrySet().stream()
                .filter(e -> e.getValue() == NamespaceRole.OWNER)
                .map(Map.Entry::getKey)
                .toList());

        return new SearchVisibilityScope(
                userId,
                memberNamespaceIds,
                adminNamespaceIds,
                hasPlatformWideReadAccess(platformRoles)
        );
    }

    private boolean hasPlatformWideReadAccess(Set<String> platformRoles) {
        // Super admins should use a dedicated admin interface, not the public portal
        return false;
    }

    private SearchResponse searchVisibleSkills(
            String keyword,
            Long namespaceId,
            String sortBy,
            int page,
            int size,
            List<String> labelSlugs,
            SearchVisibilityScope scope,
            boolean requireInstallableLatest,
            boolean includeUnpublished) {
        SearchResult result = searchQueryService.search(new SearchQuery(
                keyword,
                namespaceId,
                scope,
                sortBy,
                page,
                size,
                normalizeLabelSlugs(labelSlugs),
                requireInstallableLatest,
                includeUnpublished
        ));
        List<SkillSummaryResponse> pageItems = mapVisibleSkillSummaries(result.ids(), scope.userId());
        if (suiteMembershipProjection != null) {
            pageItems = suiteMembershipProjection.enrich(pageItems, scope.userId());
        }
        return new SearchResponse(pageItems, result.total(), page, size);
    }

    private List<String> normalizeLabelSlugs(List<String> labelSlugs) {
        if (labelSlugs == null || labelSlugs.isEmpty()) {
            return List.of();
        }
        return labelSlugs.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(value -> value.trim().toLowerCase(java.util.Locale.ROOT))
                .distinct()
                .toList();
    }

    List<SkillSummaryResponse> mapVisibleSkillSummaries(List<Long> skillIds, String userId) {
        if (skillIds.isEmpty()) {
            return List.of();
        }

        List<Skill> matchedSkills = skillRepository.findByIdIn(skillIds);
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

    private SkillSummaryResponse toSummaryResponse(
            Skill skill,
            Map<Long, String> namespaceSlugsById,
            Map<String, UserAccount> ownersById,
            SkillLifecycleProjectionService.Projection projection,
            String userId) {
        String namespaceSlug = namespaceSlugsById.get(skill.getNamespaceId());
        UserAccount owner = ownersById.get(skill.getOwnerId());
        SkillLifecycleProjectionService.VersionProjection headlineVersion = projection.headlineVersion();

        return new SkillSummaryResponse(
                skill.getId(),
                skill.getSlug(),
                skill.getDisplayName(),
                skill.getSummary(),
                skill.getVisibility().name(),
                skill.getStatus().name(),
                skill.getDownloadCount(),
                skill.getStarCount(),
                skill.getRatingAvg(),
                skill.getRatingCount(),
                namespaceSlug,
                skill.getUpdatedAt(),
                skill.getOwnerId(),
                owner != null
                        ? owner.getDisplayName()
                        : null,
                false,
                toLifecycleVersion(projection.headlineVersion()),
                toLifecycleVersion(projection.publishedVersion()),
                toLifecycleVersion(projection.ownerPreviewVersion()),
                projection.resolutionMode().name(),
                headlineVersion != null
                        ? complianceSnapshotProjectionService.fromParsedMetadataJson(headlineVersion.parsedMetadataJson())
                        : null,
                null,
                skill.getVisibility() == SkillVisibility.PRIVATE
                        && !skill.getOwnerId().equals(userId) ? null : SkillAvatarUrls.current(skill, namespaceSlug)
        );
    }

    private SkillLifecycleVersionResponse toLifecycleVersion(
            SkillLifecycleProjectionService.VersionProjection projection) {
        if (projection == null) {
            return null;
        }
        return new SkillLifecycleVersionResponse(
                projection.id(),
                projection.version(),
                projection.status(),
                projection.displayName(),
                projection.summary()
        );
    }

}
