package com.scb.dshhub.repository;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.service.PluginNamespaceContext;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import com.scb.dshhub.domain.plugin.service.VisibilityDecision;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginQueryService;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Executes owner-filtered pagination and batches namespace and version reads for one page. */
@Repository
@Transactional(readOnly = true)
public class JpaMyPluginQueryRepository implements MyPluginQueryRepository {
    private static final String OWN_FILTER = """
            from Plugin p where p.createdBy = :userId
              and (:filter is null or p.status = :filter)
              and (:namespace = '' or exists (
                  select 1 from Namespace n where n.id = p.namespaceId and n.slug = :namespace))
              and (:keyword = '' or locate(:keyword, lower(coalesce(p.packageName, ''))) > 0
                or locate(:keyword, lower(coalesce(p.slug, ''))) > 0
                or locate(:keyword, lower(coalesce(p.titleZh, ''))) > 0
                or locate(:keyword, lower(coalesce(p.titleEn, ''))) > 0
                or locate(:keyword, lower(coalesce(p.summaryZh, ''))) > 0
                or locate(:keyword, lower(coalesce(p.summaryEn, ''))) > 0)
            """;

    private final EntityManager entityManager;
    private final NamespaceRepository namespaces;
    private final PluginVersionRepository versions;
    private final PluginNamespaceContexts namespaceContexts;
    private final PluginQueryService queryService;

    public JpaMyPluginQueryRepository(EntityManager entityManager, NamespaceRepository namespaces,
            PluginVersionRepository versions, PluginNamespaceContexts namespaceContexts, PluginQueryService queryService) {
        this.entityManager = entityManager;
        this.namespaces = namespaces;
        this.versions = versions;
        this.namespaceContexts = namespaceContexts;
        this.queryService = queryService;
    }

    @Override
    public Page<Plugin> findOwnPlugins(String userId, PluginStatus filter, String keyword, String namespace, Pageable pageable) {
        String normalized = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        normalized = normalized.substring(0, Math.min(normalized.length(), 200));
        String namespaceSlug = namespace == null ? "" : namespace.trim();
        long total = entityManager.createQuery("select count(p) " + OWN_FILTER, Long.class)
                .setParameter("userId", userId)
                .setParameter("filter", filter)
                .setParameter("keyword", normalized)
                .setParameter("namespace", namespaceSlug).getSingleResult();
        if (pageable.getOffset() >= total) {
            return new PageImpl<>(List.of(), pageable, total);
        }
        List<Plugin> items = entityManager.createQuery("select p " + OWN_FILTER
                        + " order by p.updatedAt desc nulls last, p.id desc", Plugin.class)
                .setParameter("userId", userId)
                .setParameter("filter", filter)
                .setParameter("keyword", normalized)
                .setParameter("namespace", namespaceSlug)
                .setFirstResult(Math.toIntExact(pageable.getOffset())).setMaxResults(pageable.getPageSize())
                .getResultList();
        return new PageImpl<>(items, pageable, total);
    }

    @Override
    public List<PluginSummaryResponse> getPluginSummaries(List<Plugin> pageItems, String userId) {
        if (pageItems.isEmpty()) {
            return List.of();
        }
        Map<Long, Namespace> namespacesById = namespacesById(pageItems);
        Map<Long, List<PluginVersion>> versionsByPlugin = loadListedVersions(pageItems);
        var actor = PluginVisibilityActor.of(userId, java.util.Set.of(), false);
        List<PluginSummaryResponse> items = new ArrayList<>(pageItems.size());
        for (Plugin plugin : pageItems) {
            Namespace namespace = namespacesById.get(plugin.getNamespaceId());
            if (namespace == null) {
                continue;
            }
            PluginNamespaceContext context = namespaceContexts.contextOf(namespace);
            VisibilityDecision decision = PluginVisibilityPolicy.evaluate(plugin, context, actor);
            List<PluginVersion> listedVersions = versionsByPlugin.getOrDefault(plugin.getId(), List.of());
            PluginVersion published = listedVersions.isEmpty() ? null : listedVersions.getFirst();
            var publishedVersion = published == null ? null : new PluginSummaryResponse.PublishedVersion(
                    published.getId(), published.getVersion(), published.getStatus(), published.getPublishTimestamp());
            items.add(new PluginSummaryResponse(
                    plugin.getId(),
                    namespace.getSlug(),
                    plugin.getSlug(),
                    plugin.getPackageName(),
                    titleOf(plugin),
                    descriptionOf(plugin),
                    queryService.iconUrl(plugin.getIconKey()),
                    firstNonBlank(plugin.getAuthorDisplay(), namespace.getDisplayName()),
                    publishedVersion == null ? null : publishedVersion.version(),
                    plugin.getStatus(),
                    publishedVersion,
                    plugin.getPromptCopyCount(),
                    plugin.getVisibility().name(),
                    context.isPublic(),
                    decision.statusKey(),
                    decision.noticeKey(),
                    null, null));
        }
        return items;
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

    private Map<Long, List<PluginVersion>> loadListedVersions(List<Plugin> plugins) {
        if (plugins.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = plugins.stream().map(Plugin::getId).toList();
        Map<Long, List<PluginVersion>> result = new LinkedHashMap<>();
        for (PluginVersion version : versions.findListedByPluginIdIn(ids)) {
            result.computeIfAbsent(version.getPluginId(), key -> new ArrayList<>()).add(version);
        }
        result.values().forEach(list -> list.sort(Comparator
                .comparing(PluginVersion::getPublishTimestamp, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(PluginVersion::getId, Comparator.reverseOrder())));
        return result;
    }

    /**
     * 「我的插件」失败态投影：每个插件取最新一条停在待上架态的上传型来源版本。
     * 只在作者视角出现（作者可见失败原因与重试入口，design §4.6 附表）；
     * 列表投影不下发 {@code publishAttempt} 等重试细节——作者需要的是"卡在哪"与"能不能重试"。
     */
    @Override
    public Map<Long, PluginVersion> getAwaitingPublication(List<Plugin> plugins) {
        if (plugins.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = plugins.stream().map(Plugin::getId).toList();
        Map<Long, PluginVersion> result = new LinkedHashMap<>();
        for (PluginVersion version : versions.findAwaitingPublicationByPluginIdIn(ids)) {
            result.putIfAbsent(version.getPluginId(), version);
        }
        return result;
    }

    private static LocalizedText titleOf(Plugin plugin) {
        String zh = blankToNull(plugin.getTitleZh());
        String en = blankToNull(plugin.getTitleEn());
        return zh == null && en == null ? null : new LocalizedText(zh, en, null, null);
    }

    private static LocalizedText descriptionOf(Plugin plugin) {
        String zh = blankToNull(plugin.getSummaryZh());
        String en = blankToNull(plugin.getSummaryEn());
        return zh == null && en == null ? null : new LocalizedText(zh, en, null, null);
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
