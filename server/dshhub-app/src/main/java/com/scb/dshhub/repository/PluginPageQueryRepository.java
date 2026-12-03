package com.scb.dshhub.repository;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.service.PluginNamespaceContext;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import com.scb.dshhub.domain.plugin.service.VisibilityDecision;
import com.scb.dshhub.dto.PluginCardResponse;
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
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 市场卡片与「我的插件」两处列表投影（{@code design §7.1}、{@code §7.3}）。
 *
 * <p>三条硬约束，改错任何一条都会让 {@code §16} S26 ④ 变红：
 * <ol>
 *   <li><b>可见性判定只调策略</b>：查询里刻意<b>不出现</b> {@code visibility = 'PUBLIC'} 或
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

    /** 市场搜索默认页大小。 */
    public static final int DEFAULT_MARKET_PAGE_SIZE = 20;

    /** 「我的插件」默认页大小（{@code design §7.3}）。 */
    public static final int DEFAULT_DASHBOARD_PAGE_SIZE = 20;

    /** 页大小上限（{@code design §7.1} 的 {@code maximum: 48}）；超出按上限截断而不是 400。 */
    public static final int MAX_PAGE_SIZE = 48;

    /** 关键词最大长度（{@code design §7.1} 的 {@code maxLength: 200}）。 */
    public static final int MAX_KEYWORD_LENGTH = 200;

    /**
     * 市场候选集：结构条件与索引收录前置条件逐字一致（状态 / 下架 / 释放包名）。
     *
     * <p>刻意<b>不含</b>可见性与空间公开性：那是策略的事，见类注释第 1 条。
     */
    private static final String MARKET_CANDIDATE_CONDITIONS =
            "select p from Plugin p"
                    + " where p.status = com.scb.dshhub.domain.plugin.PluginStatus.LISTED"
                    + " and p.removedAt is null"
                    + " and p.nameReleasedAt is null";

    public static final String MARKET_CANDIDATE_JPQL = MARKET_CANDIDATE_CONDITIONS + " order by p.id";

    private static final String MARKET_LABEL_CONDITION =
            " and exists (select l.id from PluginLabel l, LabelDefinition d"
            + " where l.pluginId = p.id and l.labelId = d.id and lower(d.slug) in :labels"
            + " and d.visibleInFilter = true)";

    /** 「我的插件」：只按创建者取，未上架状态也要能看到（作者视角）。 */
    public static final String OWN_PLUGINS_JPQL =
            "select p from Plugin p where p.createdBy = :createdBy";

    /** 市场排序口径（{@code design §7.1} 的 {@code sort} 枚举）。 */
    public enum MarketSort {
        NEWEST("newest"),
        NAME("name"),
        COPY_COUNT("copyCount");

        private final String wireValue;

        MarketSort(String wireValue) {
            this.wireValue = wireValue;
        }

        public String wireValue() {
            return wireValue;
        }

        /**
         * 解析查询参数。
         *
         * @param raw 原始 {@code sort} 参数；{@code null}/空串按 {@link #NEWEST}
         * @return 解析结果；未知取值返回 {@link java.util.Optional#empty()}，
         *         由控制器决定拒绝还是降级（不在仓储里吞掉一个拼错的参数）
         */
        public static java.util.Optional<MarketSort> parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return java.util.Optional.of(NEWEST);
            }
            String normalized = raw.trim();
            for (MarketSort candidate : values()) {
                if (candidate.wireValue.equals(normalized)) {
                    return java.util.Optional.of(candidate);
                }
            }
            return java.util.Optional.empty();
        }
    }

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

    /**
     * 插件搜索一页。指定空间且调用方是该空间成员时，附带空间管理字段。
     *
     * <p>可见性过滤发生在内存里而不是 SQL 里，因此分页必须"先过滤、后切片"：
     * 若先按 SQL 分页再过滤，一页 24 条里可能只剩 9 条，用户会看到"明明有结果却空半页"。
     *
     * @param keyword 关键词（包名 / 标题 / 简介 / slug，忽略大小写）
     * @param namespaceSlug 可选的空间 slug
     * @param labels 可选的标签 slug 列表，命中任意可见标签即匹配
     * @param sort 排序口径
     * @param page 页码，从 0 开始；负数按 0
     * @param size 页大小；超出上限按 48 截断
     * @param includeLabels 是否附带本页插件的标签
     * @param actor 可信请求上下文投影
     * @return 卡片页
     */
    @Transactional(readOnly = true)
    public PluginPage loadSearchPage(String keyword, String namespaceSlug, List<String> labels,
                                     MarketSort sort, int page, int size, boolean includeLabels,
                                     PluginVisibilityActor actor) {
        if (actor.id() != null && !actor.memberNamespaceIds().isEmpty()
                && namespaceSlug != null && !namespaceSlug.isBlank()) {
            var namespace = namespaces.findBySlug(namespaceSlug.trim())
                    .filter(candidate -> actor.memberNamespaceIds().contains(candidate.getId()))
                    .orElse(null);
            if (namespace != null) {
                PluginNamespaceContext context = namespaceContexts.contextOf(namespace);
                List<Plugin> candidates = loadSearchCandidates(labels, namespace.getId());
                return buildSearchPage(candidates, Map.of(namespace.getId(), namespace), keyword, null, sort,
                        page, size, includeLabels, actor, context);
            }
        }
        List<Plugin> candidates = loadSearchCandidates(labels, null);
        return buildMarketPage(candidates, namespacesById(candidates), keyword, namespaceSlug, sort, page, size,
                includeLabels, actor);
    }

    private List<Plugin> loadSearchCandidates(List<String> labels, Long namespaceId) {
        var labelSlugs = labels == null ? List.<String>of() : labels.stream()
                .filter(label -> label != null && !label.isBlank())
                .map(label -> label.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
        String conditions = namespaceId == null ? MARKET_CANDIDATE_CONDITIONS
                : "select p from Plugin p where p.namespaceId = :namespaceId and p.nameReleasedAt is null";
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

    /**
     * 市场投影（可单测的部分：不碰 {@link EntityManager}）。
     *
     * @param candidates 结构条件命中的插件
     * @param namespacesById 空间投影，缺失的插件整体跳过（数据完整性问题）
     * @param keyword 关键词
     * @param namespaceSlug 可选的空间 slug
     * @param sort 排序口径
     * @param page 页码
     * @param size 页大小
     * @param includeLabels 是否附带本页插件的标签
     * @param actor 可信请求上下文投影
     * @return 卡片页
     */
    PluginPage buildMarketPage(List<Plugin> candidates,
                               Map<Long, Namespace> namespacesById,
                               String keyword,
                               String namespaceSlug,
                               MarketSort sort,
                               int page,
                               int size,
                               boolean includeLabels,
                               PluginVisibilityActor actor) {
        return buildSearchPage(candidates, namespacesById, keyword, namespaceSlug, sort, page, size,
                includeLabels, actor, null);
    }

    private PluginPage buildSearchPage(List<Plugin> candidates, Map<Long, Namespace> namespacesById,
                                       String keyword, String namespaceSlug, MarketSort sort, int page, int size,
                                       boolean includeLabels, PluginVisibilityActor actor,
                                       PluginNamespaceContext managedNamespace) {
        int safeSize = clampSize(size, DEFAULT_MARKET_PAGE_SIZE);
        int safePage = Math.max(page, 0);

        String selectedNamespace = namespaceSlug == null || namespaceSlug.isBlank() ? null : namespaceSlug.trim();
        List<Plugin> visible = new ArrayList<>();
        for (Plugin plugin : candidates) {
            Namespace namespace = namespacesById.get(plugin.getNamespaceId());
            if (namespace == null || (selectedNamespace != null && !selectedNamespace.equals(namespace.getSlug()))) {
                continue;
            }
            var visibility = decisionFor(plugin, namespace, actor);
            if (!(managedNamespace == null ? visibility.inIndex() : visibility.canView())) {
                continue;
            }
            visible.add(plugin);
        }

        List<Plugin> filtered = filterByKeyword(visible, keyword);
        Map<Long, List<PluginVersion>> versionsByPlugin = loadListedVersions(filtered);
        List<Plugin> ordered = new ArrayList<>(filtered);
        ordered.sort(marketComparator(sort, versionsByPlugin));
        List<Plugin> pageItems = slice(ordered, safePage, safeSize);
        Map<Long, List<SkillLabelDto>> labelsByPlugin = includeLabels && !pageItems.isEmpty()
                ? labelQuery.findByPluginIds(pageItems.stream().map(Plugin::getId).toList())
                : Map.of();
        Map<Long, PluginCardResponse.Management> management = managedNamespace == null ? Map.of()
                : namespacePluginQuery.managementByPlugin(pageItems, managedNamespace, actor, versionsByPlugin.keySet());

        List<PluginCardResponse> items = new ArrayList<>(pageItems.size());
        for (Plugin plugin : pageItems) {
            Namespace namespace = namespacesById.get(plugin.getNamespaceId());
            PluginNamespaceContext context = namespaceContexts.contextOf(namespace);
            VisibilityDecision decision = PluginVisibilityPolicy.evaluate(plugin, context, actor);
            items.add(new PluginCardResponse(
                    namespace.getSlug(),
                    plugin.getSlug(),
                    plugin.getPackageName(),
                    titleOf(plugin),
                    descriptionOf(plugin),
                    queryService.iconUrl(plugin.getIconKey()),
                    firstNonBlank(plugin.getAuthorDisplay(), namespace.getDisplayName()),
                    latestVersion(versionsByPlugin.get(plugin.getId())),
                    plugin.getPromptCopyCount(),
                    plugin.getVisibility().name(),
                    context.isPublic(),
                    decision.statusKey(),
                    decision.noticeKey(),
                    includeLabels ? labelsByPlugin.getOrDefault(plugin.getId(), List.of()) : null,
                    management.get(plugin.getId())));
        }
        return new PluginPage(items, filtered.size());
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

    private VisibilityDecision decisionFor(Plugin plugin, Namespace namespace, PluginVisibilityActor actor) {
        PluginNamespaceContext context = namespaceContexts.contextOf(namespace);
        return PluginVisibilityPolicy.evaluate(plugin, context, actor);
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

    private Comparator<Plugin> marketComparator(MarketSort sort,
                                                Map<Long, List<PluginVersion>> versionsByPlugin) {
        Comparator<Plugin> byId = Comparator.comparing(Plugin::getId);
        return switch (sort == null ? MarketSort.NEWEST : sort) {
            case COPY_COUNT -> Comparator
                    .comparingLong(Plugin::getPromptCopyCount).reversed()
                    .thenComparing(byId);
            case NAME -> Comparator
                    .comparing(PluginPageQueryRepository::sortName, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(byId);
            case NEWEST -> Comparator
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

    private static List<Plugin> filterByKeyword(List<Plugin> plugins, String keyword) {
        String needle = normalizeKeyword(keyword);
        if (needle.isEmpty()) {
            return plugins;
        }
        List<Plugin> matches = new ArrayList<>();
        for (Plugin plugin : plugins) {
            if (contains(plugin.getPackageName(), needle)
                    || contains(plugin.getSlug(), needle)
                    || contains(plugin.getTitleZh(), needle)
                    || contains(plugin.getTitleEn(), needle)
                    || contains(plugin.getSummaryZh(), needle)
                    || contains(plugin.getSummaryEn(), needle)) {
                matches.add(plugin);
            }
        }
        return matches;
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static String normalizeKeyword(String keyword) {
        if (keyword == null) {
            return "";
        }
        String trimmed = keyword.trim().toLowerCase(Locale.ROOT);
        if (trimmed.length() <= MAX_KEYWORD_LENGTH) {
            return trimmed;
        }
        return trimmed.substring(0, MAX_KEYWORD_LENGTH);
    }

    private static List<Plugin> slice(List<Plugin> ordered, int page, int size) {
        long from = (long) page * size;
        if (from >= ordered.size()) {
            return List.of();
        }
        int start = (int) from;
        int end = Math.min(start + size, ordered.size());
        return ordered.subList(start, end);
    }

    private static int clampSize(int size, int defaultSize) {
        if (size <= 0) {
            return defaultSize;
        }
        return Math.min(size, MAX_PAGE_SIZE);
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
