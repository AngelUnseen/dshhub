package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy;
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
 * 用于整合当前用户拥有的插件列表，并包含其生命周期上下文的应用服务。
 */
@Service
public class MyPluginAppService {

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
            Set.of("PENDING_REVIEW", "PUBLISHING", "PUBLISH_FAILED");

    private final PluginRepository pluginRepository;
    private final MyPluginQueryRepository myPluginQueryRepository;
    private final HiddenPluginQueryRepository hiddenPluginQueryRepository;
    private final PluginLifecycleProjectionService pluginLifecycleProjectionService;
    private final NamespaceRepository namespaceRepository;
    private final PluginOwnerAccessPolicy pluginOwnerAccessPolicy;

    /** 构造注入各仓储与生命周期投影服务，编排「我的插件」查询链路。 */
    public MyPluginAppService(PluginRepository pluginRepository,
                              MyPluginQueryRepository myPluginQueryRepository,
                              HiddenPluginQueryRepository hiddenPluginQueryRepository,
                              PluginLifecycleProjectionService pluginLifecycleProjectionService,
                              NamespaceRepository namespaceRepository,
                              PluginOwnerAccessPolicy pluginOwnerAccessPolicy) {
        this.pluginRepository = pluginRepository;
        this.myPluginQueryRepository = myPluginQueryRepository;
        this.hiddenPluginQueryRepository = hiddenPluginQueryRepository;
        this.pluginLifecycleProjectionService = pluginLifecycleProjectionService;
        this.namespaceRepository = namespaceRepository;
        this.pluginOwnerAccessPolicy = pluginOwnerAccessPolicy;
    }

    /**
     * 按默认条件分页查询当前用户拥有的插件（等价于无筛选、无关键词、全命名空间的 ALL 视图）。
     *
     * @param userId 当前用户 ID
     * @param page   页码（从 0 开始）
     * @param size   每页条数
     * @return 插件摘要分页结果
     */
    public PageResponse<PluginSummaryResponse> listMyPlugins(String userId, int page, int size) {
        return listMyPlugins(userId, page, size, null, null, null, Set.of());
    }

    /**
     * 按筛选条件分页查询当前用户拥有的插件（不带关键词与命名空间过滤）。
     *
     * @param userId    当前用户 ID
     * @param page      页码（从 0 开始）
     * @param size      每页条数
     * @param filter    筛选条件（ALL/PENDING_REVIEW/PUBLISHED/REJECTED/ARCHIVED/HIDDEN，非法值按 ALL 处理）
     * @param platformRoles 平台角色集合，仅 HIDDEN 视图用于 SUPER_ADMIN 权限判定
     * @return 插件摘要分页结果
     */
    public PageResponse<PluginSummaryResponse> listMyPlugins(String userId,
                                                             int page,
                                                             int size,
                                                             String filter,
                                                             Set<String> platformRoles) {
        return listMyPlugins(userId, page, size, filter, null, null, platformRoles);
    }

    /**
     * 「我的插件」列表主入口：解析筛选条件后路由到对应查询路径，
     * 并为非 HIDDEN 视图补充待发布版本的出版上下文。
     *
     * <p>路由规则：PENDING_REVIEW 走专用 SQL；HIDDEN 走平台隐藏治理视图；
     * 无筛选/关键词/命名空间的 ALL 走 owner 快查询；其余走内存筛选分页。</p>
     *
     * @param userId        当前用户 ID
     * @param page          页码（从 0 开始）
     * @param size          每页条数
     * @param filter        筛选条件，可空（按 ALL 处理）
     * @param keyword       搜索关键词，可空
     * @param namespace     命名空间 slug，可空
     * @param platformRoles 平台角色集合，仅 HIDDEN 视图用于 SUPER_ADMIN 权限判定
     * @return 插件摘要分页结果
     */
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
                    userId, keyword, resolveNamespaceId(namespace), PageRequest.of(page, size));
        } else if (normalizedFilter == MyPluginFilter.HIDDEN) {
            pluginPage = listHiddenPlugins(page, size, keyword, namespace, platformRoles);
        } else if (normalizedFilter == MyPluginFilter.ALL
                && (keyword == null || keyword.isBlank())
                && (namespace == null || namespace.isBlank())) {
            pluginPage = pluginRepository.findVisibleByOwnerId(userId, PageRequest.of(page, size));
        } else {
            pluginPage = filterPlugins(userId, page, size, normalizedFilter, keyword, namespace);
        }

        List<PluginSummaryResponse> items = normalizedFilter == MyPluginFilter.HIDDEN
                ? myPluginQueryRepository.getHiddenPluginSummaries(pluginPage.getContent())
                : myPluginQueryRepository.getPluginSummaries(pluginPage.getContent(), userId);

        if (normalizedFilter != MyPluginFilter.HIDDEN) {
            Map<Long, Plugin> pluginsById = pluginPage.getContent().stream()
                    .collect(java.util.stream.Collectors.toMap(Plugin::getId, plugin -> plugin));
            // 待审可见范围申请：与技能侧同一张 review_task、同一份口径，一页一次批量回查。
            Map<Long, PluginSummaryResponse.ManagementState> states =
                    myPluginQueryRepository.getPendingVisibilityRequests(pluginPage.getContent());
            items = items.stream().map(item -> {
                Plugin plugin = pluginsById.get(item.id());
                // 只读降级与技能侧同源：作者被移出 TEAM 空间后，「我的插件」只展示不给改。
                boolean readOnly = plugin != null
                        && pluginOwnerAccessPolicy.isReadOnly(plugin, userId, platformRoles);
                // 待发布版本（awaitingPublishVersion / publishError）由查询仓储从同一份生命周期投影写入，
                // 这里不再二次查询补写：两处来源迟早给出互相矛盾的版本号。
                var state = states.get(item.id());
                return item.withManagementState(new PluginSummaryResponse.ManagementState(
                        state == null ? null : state.requestedVisibility(),
                        state == null ? null : state.reviewTaskId(), readOnly));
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

    /**
     * 将命名空间 slug 解析为命名空间 ID；空值返回 null 表示不过滤，
     * slug 不存在时返回 -1L 作为「必然不匹配」的哨兵值。
     */
    private Long resolveNamespaceId(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            return null;
        }
        return namespaceRepository.findBySlug(namespace.trim())
                .map(Namespace::getId)
                .orElse(-1L);
    }

    /** 关键词归一化：去首尾空白并转小写；空白关键词返回 null 表示不过滤。 */
    private String normalizeKeyword(String keyword) {
        return keyword != null && !keyword.isBlank()
                ? keyword.trim().toLowerCase(Locale.ROOT)
                : null;
    }

    /** 对内存筛选结果做手动分页，构造与 DB 分页结构一致的 PageImpl。 */
    private Page<Plugin> page(List<Plugin> plugins, int page, int size) {
        int fromIndex = Math.min(page * size, plugins.size());
        int toIndex = Math.min(fromIndex + size, plugins.size());
        return new PageImpl<>(plugins.subList(fromIndex, toIndex), PageRequest.of(page, size), plugins.size());
    }

    /**
     * 命名空间匹配判定：null 表示未指定（全部匹配）；
     * -1L 为 slug 不存在的哨兵值（一律不匹配）。
     */
    private boolean matchesNamespace(Plugin plugin, Long namespaceId) {
        if (namespaceId == null) {
            return true;
        }
        if (namespaceId == -1L) {
            return false;
        }
        return plugin.getNamespaceId().equals(namespaceId);
    }

    /** 关键词模糊匹配：命中 slug、展示名或简介任一字段即视为匹配；null 关键词表示不过滤。 */
    private boolean matchesKeyword(Plugin plugin, String keyword) {
        if (keyword == null) {
            return true;
        }
        String slug = lower(plugin.getSlug());
        String displayName = lower(plugin.getDisplayName());
        String summary = lower(plugin.getSummary());
        return slug.contains(keyword) || displayName.contains(keyword) || summary.contains(keyword);
    }

    /** 安全小写工具：null 视为空字符串，避免关键词匹配时的空指针。 */
    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    /**
     * 生命周期筛选：归档独占一档；ALL 包含归档（与「我的技能」同口径），
     * 其余筛选排除隐藏与归档。
     * 「待审」不再读插件状态，而是「还没有已上架版本 + 存在待审/待发版本」。
     */
    private boolean matchesFilter(Plugin plugin, MyPluginFilter filter, Map<Long, PluginVersion> awaiting) {
        // 与技能侧同一顺序：隐藏先排除，再判归档。隐藏是平台裁决，归档是作者治理终态；
        // 隐藏的插件只能从 HIDDEN 视图（超管）看到，任何作者维度筛选都不应再吐出来。
        if (plugin.isHidden()) {
            return false;
        }
        if (filter == MyPluginFilter.ARCHIVED) {
            return plugin.getStatus() == PluginStatus.ARCHIVED;
        }
        if (filter == MyPluginFilter.ALL) {
            return true;
        }
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            return false;
        }

        PluginLifecycleProjectionService.Projection projection = pluginLifecycleProjectionService.projectForOwnerSummary(plugin);
        PluginLifecycleProjectionService.VersionProjection preview = projection.ownerPreviewVersion();
        PluginLifecycleProjectionService.VersionProjection published = projection.publishedVersion();

        return switch (filter) {
            case PENDING_REVIEW -> !plugin.hasPublishedVersion()
                    && ((preview != null && PENDING_VERSION_STATUSES.contains(preview.status()))
                        || awaiting.containsKey(plugin.getId()));
            case PUBLISHED -> published != null;
            case REJECTED -> preview != null && "REJECTED".equals(preview.status());
            case ALL, ARCHIVED, HIDDEN -> true;
        };
    }

    /** 筛选参数解析：空值或非法枚举名均降级为 ALL，不向调用方抛出异常。 */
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
