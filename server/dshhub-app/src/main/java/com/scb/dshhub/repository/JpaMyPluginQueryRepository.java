package com.scb.dshhub.repository;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.service.PluginNamespaceContext;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import com.scb.dshhub.domain.plugin.service.VisibilityDecision;
import com.scb.dshhub.dto.PluginLifecycleVersionResponse;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginOwnerDisplayNames;
import com.scb.dshhub.service.plugin.PluginQueryService;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
            from Plugin p where p.ownerId = :userId
              and (:namespaceId is null or p.namespaceId = :namespaceId)
              and (:keyword = '' or locate(:keyword, lower(coalesce(p.packageName, ''))) > 0
                or locate(:keyword, lower(coalesce(p.slug, ''))) > 0
                or locate(:keyword, lower(coalesce(p.displayName, ''))) > 0
                or locate(:keyword, lower(coalesce(p.summary, ''))) > 0)
            """;

    /**
     * 与 {@code PluginLifecycleProjectionService} 的 owner 版本解析同构的原生谓词：
     * published 取 PUBLISHED 的最新版本；preview 取比 published 更新的非 PUBLISHED/YANKED 版本。
     * count 与 rows 共用这段 SQL，保证 total 与分页内容一致。
     */
    private static final String PENDING_FROM_WHERE = """
            FROM plugin p
            LEFT JOIN LATERAL (
                SELECT published.id, published.created_at FROM plugin_version published
                WHERE published.plugin_id = p.id AND published.status = 'PUBLISHED'
                ORDER BY published.published_at DESC NULLS LAST,
                         published.created_at DESC, published.id DESC
                LIMIT 1
            ) published ON TRUE
            LEFT JOIN LATERAL (
                SELECT work.status FROM plugin_version work
                WHERE work.plugin_id = p.id AND work.status NOT IN ('PUBLISHED', 'YANKED')
                  AND (published.id IS NULL OR (work.created_at, work.id) > (published.created_at, published.id))
                ORDER BY work.created_at DESC, work.id DESC LIMIT 1
            ) preview ON TRUE
            WHERE p.owner_id = :ownerId AND p.hidden = FALSE
              AND p.status <> 'ARCHIVED'
              AND (CAST(:namespaceId AS BIGINT) IS NULL OR p.namespace_id = :namespaceId)
              AND (:keyword = '' OR POSITION(:keyword IN LOWER(COALESCE(p.package_name, ''))) > 0
                   OR POSITION(:keyword IN LOWER(COALESCE(p.slug, ''))) > 0
                   OR POSITION(:keyword IN LOWER(COALESCE(p.display_name, ''))) > 0
                   OR POSITION(:keyword IN LOWER(COALESCE(p.summary, ''))) > 0)
              AND (published.id IS NULL
                   OR preview.status IN ('DRAFT', 'SCANNING', 'SCAN_FAILED', 'UPLOADED',
                                         'PENDING_REVIEW', 'PUBLISHING', 'PUBLISH_FAILED')
                   OR EXISTS (
                       SELECT 1 FROM plugin_version awaiting
                       WHERE awaiting.plugin_id = p.id
                         AND awaiting.submission_source IN ('zip', 'folder')
                         AND awaiting.status IN ('PUBLISHING', 'PUBLISH_FAILED')
                   ))
            """;

    private final EntityManager entityManager;
    private final NamespaceRepository namespaces;
    private final PluginVersionRepository versions;
    private final PluginNamespaceContexts namespaceContexts;
    private final PluginQueryService queryService;
    private final PluginOwnerDisplayNames ownerDisplayNames;

    public JpaMyPluginQueryRepository(EntityManager entityManager, NamespaceRepository namespaces,
            PluginVersionRepository versions, PluginNamespaceContexts namespaceContexts,
            PluginQueryService queryService, PluginOwnerDisplayNames ownerDisplayNames) {
        this.entityManager = entityManager;
        this.namespaces = namespaces;
        this.versions = versions;
        this.namespaceContexts = namespaceContexts;
        this.queryService = queryService;
        this.ownerDisplayNames = ownerDisplayNames;
    }

    @Override
    public List<Plugin> findOwnPlugins(String userId, String keyword, Long namespaceId) {
        String normalized = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        normalized = normalized.substring(0, Math.min(normalized.length(), 200));
        if (namespaceId != null && namespaceId == -1L) {
            return List.of();
        }
        return entityManager.createQuery("select p " + OWN_FILTER
                        + " order by p.updatedAt desc nulls last, p.id desc", Plugin.class)
                .setParameter("userId", userId)
                .setParameter("keyword", normalized)
                .setParameter("namespaceId", namespaceId)
                .getResultList();
    }

    @Override
    public Page<Plugin> findPendingPlugins(String ownerId, String keyword, Long namespaceId,
                                           Pageable pageable) {
        String query = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        // 同 JpaHiddenPluginQueryRepository：三元 else 分支会拆箱 null，显式判空。
        Long resolvedNamespaceId = namespaceId;
        if (resolvedNamespaceId != null && resolvedNamespaceId == -1L) {
            resolvedNamespaceId = -1L;
        }
        var rows = entityManager.createNativeQuery("SELECT p.* " + PENDING_FROM_WHERE
                + " ORDER BY p.updated_at DESC NULLS LAST, p.id DESC", Plugin.class);
        var count = entityManager.createNativeQuery("SELECT COUNT(*) " + PENDING_FROM_WHERE);
        for (var statement : List.of(rows, count)) {
            statement.setParameter("ownerId", ownerId)
                    .setParameter("keyword", query)
                    .setParameter("namespaceId", resolvedNamespaceId);
        }
        @SuppressWarnings("unchecked")
        List<Plugin> items = rows.setFirstResult((int) pageable.getOffset())
                .setMaxResults(pageable.getPageSize()).getResultList();
        return new PageImpl<>(items, pageable, ((Number) count.getSingleResult()).longValue());
    }

    @Override
    public List<PluginSummaryResponse> getPluginSummaries(List<Plugin> pageItems, String userId) {
        if (pageItems.isEmpty()) {
            return List.of();
        }
        Map<Long, Namespace> namespacesById = namespacesById(pageItems);
        Map<Long, List<PluginVersion>> versionsByPlugin = loadPublishedVersions(pageItems);
        Map<String, String> ownerNames = ownerNames(pageItems);
        // 「我的插件」不看空间成员身份：只认作者本人，所以角色表为空（与技能侧同口径）。
        List<PluginSummaryResponse> items = new ArrayList<>(pageItems.size());
        for (Plugin plugin : pageItems) {
            Namespace namespace = namespacesById.get(plugin.getNamespaceId());
            if (namespace == null) {
                continue;
            }
            VisibilityDecision decision = PluginVisibilityPolicy.evaluate(plugin,
                    namespaceContexts.contextOf(namespace), userId, Map.of(), Set.of());
            items.add(toSummary(plugin, namespace, versionsByPlugin.getOrDefault(plugin.getId(), List.of()), decision,
                    ownerNames));
        }
        return items;
    }

    @Override
    public List<PluginSummaryResponse> getHiddenPluginSummaries(List<Plugin> pageItems) {
        if (pageItems.isEmpty()) {
            return List.of();
        }
        Map<Long, Namespace> namespacesById = namespacesById(pageItems);
        Map<Long, List<PluginVersion>> versionsByPlugin = loadPublishedVersions(pageItems);
        Map<String, String> ownerNames = ownerNames(pageItems);
        // 隐藏视图跨 owner 且只给 SUPER_ADMIN：不查发布等待态，也不生成管理入口。
        List<PluginSummaryResponse> items = new ArrayList<>(pageItems.size());
        for (Plugin plugin : pageItems) {
            Namespace namespace = namespacesById.get(plugin.getNamespaceId());
            if (namespace == null) {
                continue;
            }
            VisibilityDecision decision = PluginVisibilityPolicy.evaluate(plugin,
                    namespaceContexts.contextOf(namespace), "governance", Map.of(), Set.of("SUPER_ADMIN"));
            items.add(toSummary(plugin, namespace, versionsByPlugin.getOrDefault(plugin.getId(), List.of()), decision,
                    ownerNames));
        }
        return items;
    }

    private PluginSummaryResponse toSummary(Plugin plugin, Namespace namespace, List<PluginVersion> listedVersions,
                                            VisibilityDecision decision, Map<String, String> ownerNames) {
        PluginNamespaceContext context = namespaceContexts.contextOf(namespace);
        PluginVersion published = listedVersions.isEmpty() ? null : listedVersions.getFirst();
        var publishedVersion = published == null ? null : new PluginLifecycleVersionResponse(
                published.getId(), published.getVersion(), published.getStatus().name());
        return new PluginSummaryResponse(
                plugin.getId(),
                namespace.getSlug(),
                plugin.getSlug(),
                plugin.getPackageName(),
                blankToNull(plugin.getDisplayName()),
                blankToNull(plugin.getSummary()),
                queryService.avatarUrl(plugin.getActiveAvatarId()),
                firstNonBlank(ownerNames.get(plugin.getOwnerId()), namespace.getDisplayName()),
                plugin.getStatus(),
                publishedVersion,
                plugin.getPromptCopyCount(),
                plugin.getVisibility().name(),
                context.isPublic(),
                decision.statusKey(),
                decision.noticeKey(),
                null, null, null,
                plugin.isHidden(),
                // 作者工作区投影由应用服务按身份补（见 MyPluginAppService）。
                null);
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

    private Map<Long, List<PluginVersion>> loadPublishedVersions(List<Plugin> plugins) {
        if (plugins.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = plugins.stream().map(Plugin::getId).toList();
        Map<Long, List<PluginVersion>> result = new LinkedHashMap<>();
        for (PluginVersion version : versions.findPublishedByPluginIdIn(ids)) {
            result.computeIfAbsent(version.getPluginId(), key -> new ArrayList<>()).add(version);
        }
        result.values().forEach(list -> list.sort(Comparator
                .comparing(PluginVersion::getPublishedAt, Comparator.nullsLast(Comparator.reverseOrder()))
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

    /** 本页涉及的归属人展示名（一次批量回查，避免逐条打库）。 */
    private Map<String, String> ownerNames(List<Plugin> plugins) {
        if (plugins.isEmpty()) {
            return Map.of();
        }
        return ownerDisplayNames.resolve(plugins.stream().map(Plugin::getOwnerId).toList());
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
