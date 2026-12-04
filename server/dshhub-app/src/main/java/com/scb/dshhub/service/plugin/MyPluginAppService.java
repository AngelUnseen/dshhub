package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.repository.HiddenPluginQueryRepository;
import com.scb.dshhub.repository.MyPluginQueryRepository;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * 个人插件工作台；组装流程与 {@code MySkillAppService#listMySkills} 逐行对齐：
 * parseFilter → 四路分支 → 分页后投影（HIDDEN 单独 summary）→ 非 HIDDEN 补 awaitingPublication → PageResponse。
 */
@Service
public class MyPluginAppService {

    /** 与 {@code MySkillAppService.MySkillFilter} 保持一致的六个统一筛选值。 */
    public enum MyPluginFilter {
        ALL,
        PENDING_REVIEW,
        PUBLISHED,
        REJECTED,
        ARCHIVED,
        HIDDEN
    }

    /** 工作版本落在这些状态时，视为「待审核」链路（与专用 SQL 的 preview 谓词一致）。 */
    private static final Set<String> PENDING_VERSION_STATUSES =
            Set.of("REVIEW_PENDING", "APPROVED", "PUBLISHING");

    private final PluginRepository pluginRepository;
    private final MyPluginQueryRepository myPluginQueryRepository;
    private final HiddenPluginQueryRepository hiddenPluginQueryRepository;
    private final PluginLifecycleProjectionService pluginLifecycleProjectionService;
    private final NamespaceRepository namespaceRepository;

    public MyPluginAppService(PluginRepository pluginRepository,
                              MyPluginQueryRepository myPluginQueryRepository,
                              HiddenPluginQueryRepository hiddenPluginQueryRepository,
                              PluginLifecycleProjectionService pluginLifecycleProjectionService,
                              NamespaceRepository namespaceRepository) {
        this.pluginRepository = pluginRepository;
        this.myPluginQueryRepository = myPluginQueryRepository;
        this.hiddenPluginQueryRepository = hiddenPluginQueryRepository;
        this.pluginLifecycleProjectionService = pluginLifecycleProjectionService;
        this.namespaceRepository = namespaceRepository;
    }

    public PageResponse<PluginSummaryResponse> listMyPlugins(String userId, int page, int size) {
        return listMyPlugins(userId, page, size, null, null, null, Set.of());
    }

    public PageResponse<PluginSummaryResponse> listMyPlugins(String userId,
                                                             int page,
                                                             int size,
                                                             String filter,
                                                             String keyword,
                                                             String namespace) {
        return listMyPlugins(userId, page, size, filter, keyword, namespace, Set.of());
    }

    public PageResponse<PluginSummaryResponse> listMyPlugins(String userId,
                                                             int page,
                                                             int size,
                                                             String filter,
                                                             String keyword,
                                                             String namespace,
                                                             Set<String> platformRoles) {
        MyPluginFilter normalizedFilter = parseFilter(filter);

        Page<Plugin> pluginPage;
        if (normalizedFilter == MyPluginFilter.PENDING_REVIEW) {
            pluginPage = myPluginQueryRepository.findPendingPlugins(
                    userId, normalizeKeyword(keyword), resolveNamespaceId(namespace), PageRequest.of(page, size));
        } else if (normalizedFilter == MyPluginFilter.HIDDEN) {
            pluginPage = listHiddenPlugins(page, size, keyword, namespace, platformRoles);
        } else if (normalizedFilter == MyPluginFilter.ALL
                && (keyword == null || keyword.isBlank())
                && (namespace == null || namespace.isBlank())) {
            pluginPage = pluginRepository.findByOwnerId(userId, PageRequest.of(page, size));
        } else {
            pluginPage = filterPlugins(userId, page, size, normalizedFilter, keyword, namespace);
        }

        List<PluginSummaryResponse> items = normalizedFilter == MyPluginFilter.HIDDEN
                ? myPluginQueryRepository.getHiddenPluginSummaries(pluginPage.getContent())
                : myPluginQueryRepository.getPluginSummaries(pluginPage.getContent(), userId);

        if (normalizedFilter != MyPluginFilter.HIDDEN) {
            var awaitingVersions = myPluginQueryRepository.getAwaitingPublication(pluginPage.getContent());
            items = items.stream().map(item -> {
                var awaiting = awaitingVersions.get(item.id());
                return item.withPublication(awaiting == null ? null : awaiting.getVersion(),
                        awaiting == null ? null : awaiting.getPublishError());
            }).toList();
        }

        return new PageResponse<>(items, pluginPage.getTotalElements(), pluginPage.getNumber(), pluginPage.getSize());
    }

    /**
     * 平台隐藏治理视图：仅 SUPER_ADMIN 可见，跨所有 owner，独立 DB 分页。
     */
    private Page<Plugin> listHiddenPlugins(int page,
                                           int size,
                                           String keyword,
                                           String namespace,
                                           Set<String> platformRoles) {
        PageRequest pageable = PageRequest.of(page, size);
        if (platformRoles == null || !platformRoles.contains("SUPER_ADMIN")) {
            return Page.empty(pageable);
        }
        return hiddenPluginQueryRepository.search(normalizeKeyword(keyword), resolveNamespaceId(namespace), pageable);
    }

    /**
     * 其余筛选走内存匹配 + 内存分页：候选集来自 owner_id 快查询，判定完全基于生命周期投影。
     */
    private Page<Plugin> filterPlugins(String userId,
                                       int page,
                                       int size,
                                       MyPluginFilter filter,
                                       String keyword,
                                       String namespace) {
        Long namespaceId = resolveNamespaceId(namespace);
        String normalizedKeyword = normalizeKeyword(keyword);
        List<Plugin> candidates = myPluginQueryRepository.findOwnPlugins(userId, normalizedKeyword, namespaceId);
        Map<Long, PluginVersion> awaiting = myPluginQueryRepository.getAwaitingPublication(candidates);

        List<Plugin> filtered = candidates.stream()
                .filter(plugin -> matchesNamespace(plugin, namespaceId))
                .filter(plugin -> matchesKeyword(plugin, normalizedKeyword))
                .filter(plugin -> matchesFilter(plugin, filter, awaiting))
                .toList();
        return page(filtered, page, size);
    }

    private Long resolveNamespaceId(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            return null;
        }
        return namespaceRepository.findBySlug(namespace.trim())
                .map(Namespace::getId)
                .orElse(-1L);
    }

    private String normalizeKeyword(String keyword) {
        return keyword != null && !keyword.isBlank()
                ? keyword.trim().toLowerCase(Locale.ROOT)
                : null;
    }

    private Page<Plugin> page(List<Plugin> plugins, int page, int size) {
        int fromIndex = Math.min(page * size, plugins.size());
        int toIndex = Math.min(fromIndex + size, plugins.size());
        return new PageImpl<>(plugins.subList(fromIndex, toIndex), PageRequest.of(page, size), plugins.size());
    }

    private boolean matchesNamespace(Plugin plugin, Long namespaceId) {
        if (namespaceId == null) {
            return true;
        }
        if (namespaceId == -1L) {
            return false;
        }
        return plugin.getNamespaceId().equals(namespaceId);
    }

    private boolean matchesKeyword(Plugin plugin, String keyword) {
        if (keyword == null) {
            return true;
        }
        String packageName = lower(plugin.getPackageName());
        String slug = lower(plugin.getSlug());
        String titleZh = lower(plugin.getTitleZh());
        String titleEn = lower(plugin.getTitleEn());
        String summaryZh = lower(plugin.getSummaryZh());
        String summaryEn = lower(plugin.getSummaryEn());
        return packageName.contains(keyword) || slug.contains(keyword)
                || titleZh.contains(keyword) || titleEn.contains(keyword)
                || summaryZh.contains(keyword) || summaryEn.contains(keyword);
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    /**
     * 生命周期筛选：hidden 与 status=HIDDEN 对非 HIDDEN 视图不可见（ARCHIVED 例外）；
     * ARCHIVED 单独看 REMOVED，其他筛选排除 REMOVED。
     */
    private boolean matchesFilter(Plugin plugin, MyPluginFilter filter, Map<Long, PluginVersion> awaiting) {
        // ARCHIVED 是 hidden 排除规则的例外：status=REMOVED 即归档，hidden 是正交标记。
        if (filter == MyPluginFilter.ARCHIVED) {
            return plugin.getStatus() == PluginStatus.REMOVED;
        }
        if (isHidden(plugin)) {
            return false;
        }
        if (plugin.getStatus() == PluginStatus.REMOVED) {
            return false;
        }

        PluginLifecycleProjectionService.Projection projection = pluginLifecycleProjectionService.projectForOwnerSummary(plugin);
        PluginLifecycleProjectionService.VersionProjection preview = projection.ownerPreviewVersion();
        PluginLifecycleProjectionService.VersionProjection published = projection.publishedVersion();

        return switch (filter) {
            case PENDING_REVIEW -> plugin.getStatus() == PluginStatus.PENDING
                    || (preview != null && PENDING_VERSION_STATUSES.contains(preview.status()))
                    || awaiting.containsKey(plugin.getId());
            case PUBLISHED -> published != null;
            case REJECTED -> preview != null && "REJECTED".equals(preview.status());
            case ALL, ARCHIVED, HIDDEN -> true;
        };
    }

    /** 存量 status=HIDDEN 与新增 hidden 标志合并为同一个隐藏视图。 */
    private static boolean isHidden(Plugin plugin) {
        return plugin.isHidden() || plugin.getStatus() == PluginStatus.HIDDEN;
    }

    private MyPluginFilter parseFilter(String filter) {
        if (filter == null || filter.isBlank()) {
            return MyPluginFilter.ALL;
        }
        try {
            return MyPluginFilter.valueOf(filter.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return MyPluginFilter.ALL;
        }
    }
}
