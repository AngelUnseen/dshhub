package com.scb.dshhub.repository;

import static com.scb.dshhub.repository.PluginPageSelection.clampSize;
import static com.scb.dshhub.repository.PluginPageSelection.filterByKeyword;
import static com.scb.dshhub.repository.PluginPageSelection.slice;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.service.PluginNamespaceContext;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import com.scb.dshhub.domain.plugin.service.VisibilityDecision;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.dto.PluginDashboardItemResponse;
import com.scb.dshhub.dto.PluginDashboardPage;
import com.scb.dshhub.dto.PluginPage;
import com.scb.dshhub.dto.SkillLabelDto;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginQueryService;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 市场卡片与「我的插件」两处列表投影（{@code design §7.1}、{@code §7.3}）。
 *
 * <p>三条硬约束，改错任何一条都会让 {@code §16} S26 ④ 变红：
 * <ol>
 *   <li><b>可见性判定只调策略</b>：搜索后端查询里刻意<b>不出现</b> {@code visibility = 'PUBLIC'} 或
 *       {@code is_public}（与 {@code PluginIndexQueryRepository} 同一理由）。市场页"只列
 *       {@code PUBLIC} + 公开空间"是 {@link PluginVisibilityPolicy#evaluate} 的
 *       {@code inIndex() == true} 这一件事，不是一条 SQL 条件；</li>
 *   <li><b>两处都下发 {@code promptCopyCount}、都不下发 {@code viewCount}</b>：同一个
 *       {@code plugin.prompt_copy_count} 字段三处同源（{@code PRD §10}），列表投影里再算一遍
 *       就会出现"卡片 128、详情 131"；</li>
 *   <li><b>不带任何裁决字段</b>：{@code plugin.latest_scan_verdict} 是治理信号，
 *       列表投影一旦把它读出来，前端迟早会渲染成徽标（v2.20 ② 明确撤掉）。</li>
 * </ol>
 *
 * <p>标签筛选复用技能市场的可见标签词表。
 */
@Repository
public class PluginPageQueryRepository {

    /** 「我的插件」默认页大小（{@code design §7.3}）。 */
    public static final int DEFAULT_DASHBOARD_PAGE_SIZE = 20;

    /** 「我的插件」：只按创建者取，未上架状态也要能看到（作者视角）。 */
    public static final String OWN_PLUGINS_JPQL =
            "select p from Plugin p where p.createdBy = :createdBy";

    private final EntityManager entityManager;
    private final NamespaceRepository namespaces;
    private final PluginVersionRepository versions;
    private final PluginNamespaceContexts namespaceContexts;
    private final PluginQueryService queryService;
    private final PluginLabelQueryRepository labelQuery;
    private final NamespacePluginQueryRepository namespacePluginQuery;

    public PluginPageQueryRepository(EntityManager entityManager,
                                     NamespaceRepository namespaces,
                                     PluginVersionRepository versions,
                                     PluginNamespaceContexts namespaceContexts,
                                     PluginQueryService queryService,
                                     PluginLabelQueryRepository labelQuery,
                                     NamespacePluginQueryRepository namespacePluginQuery) {
        this.entityManager = Objects.requireNonNull(entityManager, "entityManager must not be null");
        this.namespaces = Objects.requireNonNull(namespaces, "namespaces must not be null");
        this.versions = Objects.requireNonNull(versions, "versions must not be null");
        this.namespaceContexts = Objects.requireNonNull(namespaceContexts,
                "namespaceContexts must not be null");
        this.queryService = Objects.requireNonNull(queryService, "queryService must not be null");
        this.labelQuery = Objects.requireNonNull(labelQuery, "labelQuery must not be null");
        this.namespacePluginQuery = namespacePluginQuery;
    }

    /** Loads matching cards in the order supplied by the search provider. */
    public PluginPage loadSearchCards(List<Long> ids, long total, boolean includeLabels,
                                      PluginVisibilityActor actor, Long namespaceId,
                                      PluginNamespaceContext managedNamespace) {
        if (ids.isEmpty()) {
            return new PluginPage(List.of(), total);
        }
        Map<Long, Plugin> byId = new LinkedHashMap<>();
        entityManager.createQuery("select p from Plugin p where p.id in :ids", Plugin.class)
                .setParameter("ids", ids)
                .getResultList()
                .forEach(plugin -> byId.put(plugin.getId(), plugin));
        List<Plugin> plugins = ids.stream().map(byId::get).filter(Objects::nonNull).toList();
        Map<Long, Namespace> namespacesById = namespacesById(plugins);
        List<Plugin> visible = plugins.stream()
                .filter(plugin -> {
                    Namespace namespace = namespacesById.get(plugin.getNamespaceId());
                    if (namespace == null || (namespaceId != null && !namespaceId.equals(namespace.getId()))) {
                        return false;
                    }
                    var decision = PluginVisibilityPolicy.evaluate(plugin, namespaceContexts.contextOf(namespace), actor);
                    return managedNamespace == null
                            ? plugin.getStatus() == PluginStatus.LISTED
                                    && plugin.getRemovedAt() == null && plugin.getNameReleasedAt() == null
                                    && decision.inIndex()
                            : managedNamespace.id().equals(namespace.getId())
                                    && plugin.getNameReleasedAt() == null && decision.canView();
                })
                .toList();
        return projectSearchCards(visible, namespacesById, total, includeLabels, actor, managedNamespace);
    }

    /**
     * 「我的插件」一页。
     *
     * <p>只按 {@code plugin.created_by} 取，状态/裁决筛选属后续任务（T11 治理面），
     * 这里不做"顺手加一个 status 参数"：那会与审核页的筛选口径分叉。
     *
     * @param userId 当前用户 id；为空时返回空页（不查库）
     * @param keyword 关键词（包名 / 标题 / slug）
     * @param page 页码，从 0 开始
     * @param size 页大小
     * @return 条目页
     */
    @Transactional(readOnly = true)
    public PluginDashboardPage loadOwnPage(String userId, String keyword, int page, int size) {
        if (userId == null || userId.isBlank()) {
            return PluginDashboardPage.empty();
        }
        List<Plugin> owned = entityManager.createQuery(OWN_PLUGINS_JPQL, Plugin.class)
                .setParameter("createdBy", userId)
                .getResultList();
        return buildOwnPage(owned, namespacesById(owned), keyword, page, size);
    }

    PluginPage projectSearchCards(List<Plugin> pageItems, Map<Long, Namespace> namespacesById,
                                  long total, boolean includeLabels, PluginVisibilityActor actor,
                                  PluginNamespaceContext managedNamespace) {
        Map<Long, List<PluginVersion>> versionsByPlugin = loadListedVersions(pageItems);
        Map<Long, List<SkillLabelDto>> labelsByPlugin = includeLabels && !pageItems.isEmpty()
                ? labelQuery.findByPluginIds(pageItems.stream().map(Plugin::getId).toList())
                : Map.of();
        Map<Long, PluginSummaryResponse.Management> management = managedNamespace == null ? Map.of()
                : namespacePluginQuery.managementByPlugin(pageItems, managedNamespace, actor, versionsByPlugin.keySet());

        List<PluginSummaryResponse> items = new ArrayList<>(pageItems.size());
        for (Plugin plugin : pageItems) {
            Namespace namespace = namespacesById.get(plugin.getNamespaceId());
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
                    includeLabels ? labelsByPlugin.getOrDefault(plugin.getId(), List.of()) : null,
                    management.get(plugin.getId())));
        }
        return new PluginPage(items, total);
    }

    /**
     * 「我的插件」投影（可单测的部分：不碰 {@link EntityManager}）。
     *
     * <p>不做可见性过滤——查询按 {@code created_by} 取作者本人的插件，行为与可见性判定无关；
     * 在查询里再按 {@code canView} 过滤一次只会让"我刚提交的插件消失了"。行是否出现由这里的
     * 查询决定，{@code canView} 只是 {@code evaluate()} 的附属产物，本方法刻意不消费它。
     *
     * <p><b>已知偏差（D3，T07 QA 复核登记，本次不改判定策略）：</b>下面用
     * {@code PluginVisibilityActor.anonymous()} 调 {@code evaluate()}，只是为了借同一套判定拿
     * {@code statusKey} / {@code noticeKey}，代价是 {@code HIDDEN} / {@code BLOCKED} /
     * {@code REMOVED} 这类非 {@code LISTED} 的生命周期也会拿到「已上架」这档文案。该文案对非
     * {@code LISTED} 行本就不适用：正确口径是「我的插件」页先按 {@code status} 取版本状态文案，
     * 只有 {@code LISTED} 行才用 {@code statusKey} 表达"公开 / 仅命名空间 / 私有 / 仅空间内可见"。
     * 改口径属于业务策略变更（AGENTS.md：不得在实现里静默重定义业务策略），故此处只登记结论，
     * 待 T11 与产品确认后由「我的插件」页按下发字段自行取文案，本类不改判定。
     *
     * @param owned 该用户创建的插件
     * @param namespacesById 空间投影
     * @param keyword 关键词
     * @param page 页码
     * @param size 页大小
     * @return 条目页
     */
    PluginDashboardPage buildOwnPage(List<Plugin> owned,
                                     Map<Long, Namespace> namespacesById,
                                     String keyword,
                                     int page,
                                     int size) {
        int safeSize = clampSize(size, DEFAULT_DASHBOARD_PAGE_SIZE);
        int safePage = Math.max(page, 0);

        List<Plugin> filtered = filterByKeyword(owned, keyword);
        List<Plugin> ordered = new ArrayList<>(filtered);
        ordered.sort(Comparator
                .comparing(Plugin::getUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Plugin::getId, Comparator.reverseOrder()));
        List<Plugin> pageItems = slice(ordered, safePage, safeSize);
        Map<Long, List<PluginVersion>> versionsByPlugin = loadListedVersions(pageItems);
        Map<Long, PluginVersion> awaitingByPlugin = loadAwaitingPublication(pageItems);

        List<PluginDashboardItemResponse> items = new ArrayList<>(pageItems.size());
        for (Plugin plugin : pageItems) {
            Namespace namespace = namespacesById.get(plugin.getNamespaceId());
            PluginNamespaceContext context = namespace == null ? null : namespaceContexts.contextOf(namespace);
            // 事实口径（D3 登记，见方法注释）：匿名 actor 下 isAuthorOf 恒为假（它要求 actor id 非空），
            // 因此非公开行的 canView 恒为假——但本方法刻意只借 evaluate() 取 statusKey / noticeKey、
            // 不消费 canView，行是否出现由 created_by 查询决定，与该判定结果无关。
            // 生命周期非 LISTED 时的文案口径待 T11 与产品确认；不要据此收窄或绕过可见性判定。
            VisibilityDecision decision = context == null
                    ? new VisibilityDecision(false, true, null, null)
                    : PluginVisibilityPolicy.evaluate(plugin, context, PluginVisibilityActor.anonymous());
            PluginVersion awaiting = awaitingByPlugin.get(plugin.getId());
            items.add(new PluginDashboardItemResponse(
                    namespace == null ? null : namespace.getSlug(),
                    plugin.getSlug(),
                    plugin.getPackageName(),
                    plugin.getStatus().name(),
                    plugin.getVisibility().name(),
                    context != null && context.isPublic(),
                    decision.statusKey(),
                    decision.noticeKey(),
                    latestVersion(versionsByPlugin.get(plugin.getId())),
                    plugin.getPromptCopyCount(),
                    awaiting == null ? null : awaiting.getVersion(),
                    awaiting == null ? null : awaiting.getPublishError()));
        }
        return new PluginDashboardPage(items, filtered.size());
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
    private Map<Long, PluginVersion> loadAwaitingPublication(List<Plugin> plugins) {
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

    /** 最新 {@code LISTED} 版本号；无版本时 {@code null}（卡片不显示一个假的 "0.0.0"）。 */
    private String latestVersion(List<PluginVersion> listedVersions) {
        if (listedVersions == null || listedVersions.isEmpty()) {
            return null;
        }
        return listedVersions.get(0).getVersion();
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
