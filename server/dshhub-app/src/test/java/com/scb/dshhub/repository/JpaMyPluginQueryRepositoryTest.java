package com.scb.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.service.plugin.MyPluginAppService;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import static org.mockito.ArgumentMatchers.any;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService;
import com.scb.dshhub.dto.PluginLifecycleVersionResponse;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.PluginPage;
import com.scb.dshhub.search.SearchQuery;
import com.scb.dshhub.search.SearchVisibilityScope;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginOwnerDisplayNames;
import com.scb.dshhub.domain.user.UserAccountRepository;
import com.scb.dshhub.service.plugin.PluginQueryService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 市场卡片与「我的插件」两处投影（{@code §16} S26 ④、{@code PRD §4.2} / {@code §10} / {@code §11} 验收 4·22·23）。
 *
 * <p>四条断言各自对应一个"改错了用户立刻看见"的口径：
 * <ol>
 *   <li><b>只列公开空间 + PUBLIC</b>：可见性由策略判定，绝不在查询里拼条件；</li>
 *   <li><b>两处都有 {@code promptCopyCount}、都没有 {@code viewCount}</b>，也没有任何裁决字段；</li>
 *   <li><b>先过滤后分页</b>：否则一页 24 条可能只剩 9 条；</li>
 *   <li><b>「我的插件」带生命周期状态</b>：作者要能看见待审 / 被下架的条目。</li>
 * </ol>
 */
class JpaMyPluginQueryRepositoryTest {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            // 与运行时同口径：updatedAt 是 java.time 类型，缺 JSR-310 模块会在序列化时直接抛错。
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());

    private NamespaceRepository namespaces;
    private PluginVersionRepository versions;
    private com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository publicationTasks;
    private PluginQueryService queryService;
    private EntityManager entityManager;
    private JpaMyPluginQueryRepository repository;

    @BeforeEach
    void setUp() {
        namespaces = mock(NamespaceRepository.class);
        versions = mock(PluginVersionRepository.class);
        publicationTasks = mock(com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository.class);
        queryService = mock(PluginQueryService.class);
        entityManager = mock(EntityManager.class);
        // 摘要投影会顺带读待审可见范围（原生 SQL 查 review_task）；单测没有真库，
        // 这里让原生查询返回空结果，避免 createNativeQuery 未打桩返回 null 触发 NPE。
        Query nativeQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString())).thenReturn(nativeQuery);
        when(nativeQuery.setParameter(anyString(), any())).thenReturn(nativeQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        repository = new JpaMyPluginQueryRepository(entityManager, namespaces, versions,
                new PluginNamespaceContexts(), queryService,
                new PluginOwnerDisplayNames(mock(UserAccountRepository.class)),
                new com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService(
                        versions, publicationTasks, MAPPER));
        when(versions.findPublishedByPluginIdIn(anyList())).thenReturn(List.of());
    }

    private PluginPage searchMarket(List<Plugin> candidates, Map<Long, Namespace> namespacesById,
                                    String keyword, String sort, int page, int size,
                                    boolean includeLabels, SearchVisibilityScope scope) {
        var backend = new PostgresPluginFullTextQueryService(mock(EntityManager.class), namespaces, versions,
                new PluginNamespaceContexts());
        var result = backend.match(candidates, namespacesById,
                new SearchQuery(keyword, null, scope, sort, page, size));
        Map<Long, Plugin> pluginsById = new java.util.HashMap<>();
        candidates.forEach(plugin -> pluginsById.put(plugin.getId(), plugin));
        when(namespaces.findByIdIn(anyList())).thenReturn(new ArrayList<>(namespacesById.values()));
        return new PluginPage(repository.getPluginSummaries(
                result.ids().stream().map(pluginsById::get).toList(), "user-1"), result.total());
    }

    @Test
    @DisplayName("查询里不出现 visibility / is_public：可见性只由策略判定")
    void marketCandidatesNeverFilterOnVisibility() {
        String jpql = PostgresPluginFullTextQueryService.MARKET_CANDIDATE_JPQL.toLowerCase();

        assertThat(jpql).doesNotContain("visibility");
        assertThat(jpql).doesNotContain("is_public");
        assertThat(jpql).contains("pluginstatus.active");
        assertThat(jpql).contains("p.hidden = false");
        assertThat(jpql).contains("p.latestversionid is not null");
    }

    @Test
    @DisplayName("市场只列公开空间 + PUBLIC；NAMESPACE_ONLY 与私有空间一律不进")
    void marketListsOnlyPublicPluginsInPublicSpaces() {
        Plugin listed = plugin(1L, PluginVisibility.PUBLIC, 128L);
        Plugin namespaceOnly = plugin(2L, PluginVisibility.NAMESPACE_ONLY, 9L);
        Plugin inPrivateSpace = plugin(3L, PluginVisibility.PUBLIC, 5L);
        Map<Long, Namespace> namespacesById = Map.of(
                10L, namespace(10L, "team-a", NamespaceStatus.ACTIVE),
                11L, namespace(11L, "team-private", NamespaceStatus.FROZEN));
        when(listed.getNamespaceId()).thenReturn(10L);
        when(namespaceOnly.getNamespaceId()).thenReturn(10L);
        when(inPrivateSpace.getNamespaceId()).thenReturn(11L);

        PluginPage page = searchMarket(
                List.of(listed, namespaceOnly, inPrivateSpace), namespacesById,
                null, "newest", 0, 24, false,
                new SearchVisibilityScope("member", Set.of(10L, 11L), Set.of(), false));

        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.items()).extracting(PluginSummaryResponse::packageName)
                .containsExactly("dsh-plugin-1");
    }

    @Test
    @DisplayName("卡片字段集逐键锁死：有 promptCopyCount，无 viewCount、无任何裁决字段")
    void marketCardKeysAreLocked() throws Exception {
        Plugin listed = plugin(1L, PluginVisibility.PUBLIC, 128L);
        when(listed.getNamespaceId()).thenReturn(10L);
        when(queryService.avatarUrl("icon-key")).thenReturn("https://hub.example.com/dsh/icons/k.svg");
        givenListedVersion(1L, "1.2.3", 1_800_000_000L);

        PluginPage page = searchMarket(List.of(listed),
                Map.of(10L, namespace(10L, "team-a", NamespaceStatus.ACTIVE)),
                null, "newest", 0, 24, false, SearchVisibilityScope.anonymous());

        PluginSummaryResponse card = page.items().get(0);
        assertThat(card.promptCopyCount()).isEqualTo(128L);
        // 容器状态只剩 ACTIVE / ARCHIVED；「已上架」由 publishedVersion 是否为空派生。
        assertThat(card.status()).isEqualTo(PluginStatus.ACTIVE);
        assertThat(card.publishedVersion()).isNotNull();
        assertThat(card.publishedVersion()).isEqualTo(
                new PluginLifecycleVersionResponse(501L, "1.2.3", PluginVersionStatus.PUBLISHED.name()));
        assertThat(card.avatarUrl()).isEqualTo("https://hub.example.com/dsh/icons/k.svg");
        assertThat(card.visibility()).isEqualTo("PUBLIC");
        assertThat(card.namespaceIsPublic()).isTrue();
        assertThat(card.statusKey()).isEqualTo("plugin.visibility.status.published");
        assertThat(card.noticeKey()).isNull();

        Set<String> keys = keysOf(card);
        // id 按 PluginSummaryResponse 契约随条目下发（平台治理端点按 id 寻址）。
        // headlineVersion / resolutionMode 与技能侧同位置同义；ownerPreviewVersion 为空时按
        // NON_NULL 被省略——"headline 有值、preview 不出现"就是"只看到公开版本"，
        // 这道断言就是防 owner 预览漏进卡片的锁。
        assertThat(keys).containsExactlyInAnyOrder("id", "namespace", "slug", "packageName", "displayName",
                "summary", "avatarUrl", "author", "status", "publishedVersion", "promptCopyCount",
                "visibility", "namespaceIsPublic", "statusKey", "noticeKey", "hidden",
                "headlineVersion", "resolutionMode", "updatedAt");
        assertThat(card.headlineVersion()).isEqualTo(card.publishedVersion());
        assertThat(card.ownerPreviewVersion()).isNull();
        assertThat(card.resolutionMode()).isEqualTo("PUBLISHED");
        assertThat(keys).doesNotContain("management", "viewCount", "verdict", "latestScanVerdict",
                "capabilities", "redLineCodes", "installPrompt", "repositoryUrl", "title", "description");
    }

    @Test
    @DisplayName("关键词过滤命中显示名 / 简介 / slug，忽略大小写；npm 包名不参与市场检索")
    void marketFiltersByKeyword() {
        // 只靠包名匹配的插件不再命中：包名是安装坐标，不是检索词。
        Plugin byPackage = plugin(1L, PluginVisibility.PUBLIC, 10L);
        when(byPackage.getPackageName()).thenReturn("dsh-plugin-Hello");
        when(byPackage.getSlug()).thenReturn("alpha");
        Plugin bySummary = plugin(2L, PluginVisibility.PUBLIC, 20L);
        when(bySummary.getPackageName()).thenReturn("dsh-plugin-other");
        when(bySummary.getSlug()).thenReturn("beta");
        when(bySummary.getSummary()).thenReturn("能读懂 HELLO 世界");
        Plugin bySlug = plugin(3L, PluginVisibility.PUBLIC, 30L);
        when(bySlug.getPackageName()).thenReturn("dsh-plugin-third");
        when(bySlug.getSlug()).thenReturn("hello-helper");
        Plugin byDisplayName = plugin(5L, PluginVisibility.PUBLIC, 45L);
        when(byDisplayName.getPackageName()).thenReturn("dsh-plugin-fourth");
        when(byDisplayName.getSlug()).thenReturn("delta");
        when(byDisplayName.getDisplayName()).thenReturn("Hello Widget");
        Plugin unrelated = plugin(4L, PluginVisibility.PUBLIC, 40L);
        when(unrelated.getPackageName()).thenReturn("dsh-plugin-nope");
        when(unrelated.getSlug()).thenReturn("gamma");
        for (Plugin plugin : List.of(byPackage, bySummary, bySlug, byDisplayName, unrelated)) {
            when(plugin.getNamespaceId()).thenReturn(10L);
        }

        PluginPage page = searchMarket(
                List.of(byPackage, bySummary, bySlug, byDisplayName, unrelated),
                Map.of(10L, namespace(10L, "team-a", NamespaceStatus.ACTIVE)),
                "  hello ", "copyCount", 0, 24, false, SearchVisibilityScope.anonymous());

        assertThat(page.total()).isEqualTo(3L);
        assertThat(page.items()).extracting(PluginSummaryResponse::slug)
                .containsExactly("delta", "hello-helper", "beta")
                .doesNotContain("alpha");
    }

    @Test
    @DisplayName("sortBy=copyCount 按 plugin.prompt_copy_count 倒序（与详情页同源同字段）")
    void marketSortsByCopyCount() {
        Plugin low = plugin(1L, PluginVisibility.PUBLIC, 3L);
        Plugin high = plugin(2L, PluginVisibility.PUBLIC, 128L);
        Plugin mid = plugin(3L, PluginVisibility.PUBLIC, 42L);
        for (Plugin plugin : List.of(low, high, mid)) {
            when(plugin.getNamespaceId()).thenReturn(10L);
        }

        PluginPage page = searchMarket(List.of(low, high, mid),
                Map.of(10L, namespace(10L, "team-a", NamespaceStatus.ACTIVE)),
                null, "copyCount", 0, 24, false, SearchVisibilityScope.anonymous());

        assertThat(page.items()).extracting(PluginSummaryResponse::promptCopyCount)
                .containsExactly(128L, 42L, 3L);
    }

    @Test
    @DisplayName("先过滤后分页：第一页满页，total 是过滤后的总数")
    void marketPagesAfterVisibilityFiltering() {
        List<Plugin> candidates = new ArrayList<>();
        for (long id = 1; id <= 60; id++) {
            Plugin plugin = plugin(id, PluginVisibility.PUBLIC, id);
            when(plugin.getNamespaceId()).thenReturn(10L);
            candidates.add(plugin);
        }
        Map<Long, Namespace> namespacesById = Map.of(10L, namespace(10L, "team-a", NamespaceStatus.ACTIVE));

        PluginPage first = searchMarket(candidates, namespacesById, null,
                "copyCount", 0, 24, false, SearchVisibilityScope.anonymous());
        PluginPage second = searchMarket(candidates, namespacesById, null,
                "copyCount", 1, 24, false, SearchVisibilityScope.anonymous());
        PluginPage clamped = searchMarket(candidates, namespacesById, null,
                "copyCount", 0, 1_000, false, SearchVisibilityScope.anonymous());

        assertThat(first.total()).isEqualTo(60L);
        assertThat(first.items()).hasSize(24);
        assertThat(second.items()).hasSize(24);
        assertThat(second.items().get(0).promptCopyCount()).isEqualTo(36L);
        assertThat(clamped.items()).hasSize(PluginPageSelection.MAX_PAGE_SIZE);
        assertThat(PluginPageSelection.MAX_PAGE_SIZE).isEqualTo(48);
    }

    @Test
    @DisplayName("空间投影缺失的插件整体跳过，不产出半张卡（不猜空间）")
    void marketSkipsPluginsWithMissingNamespace() {
        Plugin orphan = plugin(1L, PluginVisibility.PUBLIC, 1L);
        when(orphan.getNamespaceId()).thenReturn(99L);

        PluginPage page = searchMarket(List.of(orphan), Map.of(),
                null, "newest", 0, 24, false, SearchVisibilityScope.anonymous());

        assertThat(page.items()).isEmpty();
        assertThat(page.total()).isZero();
    }

    @Test
    @DisplayName("「我的插件」：未上架也列出、带 promptCopyCount、无 viewCount / 裁决字段")
    void dashboardListsOwnPluginsRegardlessOfStatus() throws Exception {
        Plugin pending = plugin(1L, PluginVisibility.PUBLIC, 7L);
        when(pending.getStatus()).thenReturn(PluginStatus.ACTIVE);
        when(pending.getNamespaceId()).thenReturn(10L);
        when(pending.getCreatedBy()).thenReturn("user-1");

        PluginVersion awaiting = mock(PluginVersion.class);
        when(awaiting.getId()).thenReturn(2L);
        when(awaiting.getPluginId()).thenReturn(1L);
        when(awaiting.getVersion()).thenReturn("2.0.0");
        when(awaiting.getStatus()).thenReturn(PluginVersionStatus.PUBLISHING);
        // 代发诊断来自任务行：版本行不再镜像尝试次数与停机原因。
        var awaitingTask = new com.scb.dshhub.domain.plugin.PluginPublicationTask(2L, Instant.now());
        org.springframework.test.util.ReflectionTestUtils.setField(awaitingTask, "lastErrorCode", "publish.failed");
        when(publicationTasks.findByVersionIdIn(List.of(2L))).thenReturn(List.of(awaitingTask));
        when(versions.findByPluginIdIn(anyList())).thenReturn(List.of(awaiting));
        PageResponse<PluginSummaryResponse> page = ownPage(List.of(pending),
                Map.of(10L, namespace(10L, "team-a", NamespaceStatus.ACTIVE)), null, 0, 20);

        PluginSummaryResponse item = page.items().get(0);
        assertThat(item.status()).isEqualTo(PluginStatus.ACTIVE);
        assertThat(item.publishedVersion()).isNull();
        assertThat(item.awaitingPublishVersion()).isEqualTo("2.0.0");
        assertThat(item.publishError()).isEqualTo("publish.failed");
        assertThat(item.withLabels(List.of()).awaitingPublishVersion()).isEqualTo("2.0.0");
        assertThat(item.promptCopyCount()).isEqualTo(7L);
        assertThat(page.page()).isZero();
        assertThat(page.size()).isEqualTo(20);
        Set<String> keys = keysOf(item);
        // T13 新增的发布等待面：作者凭 awaitingPublishVersion/publishError 看到
        // 「已通过审核，等待发布」与脱敏原因（design §4.6 附表）；其余口径不变。
        // managementState 只在作者工作区下发（与技能侧同位置）：作者被移出空间时据此只读。
        assertThat(keys).containsExactlyInAnyOrder("id", "namespace", "slug", "packageName", "status",
                "visibility", "namespaceIsPublic", "statusKey", "noticeKey",
                "promptCopyCount", "displayName", "summary", "avatarUrl", "author", "publishedVersion",
                "awaitingPublishVersion", "publishError", "hidden", "managementState",
                "headlineVersion", "ownerPreviewVersion", "resolutionMode", "updatedAt");
        assertThat(keys).doesNotContain("management", "viewCount", "verdict", "latestScanVerdict", "capabilities",
                "redLineCodes", "title", "description", "repositoryUrl");
    }

    @Test
    @DisplayName("「我的插件」：空页不查询摘要与待发布版本")
    void dashboardReturnsEmptyPageForAnonymousCaller() {
        assertThat(repository.getPluginSummaries(List.of(), "user-1")).isEmpty();
        assertThat(repository.getAwaitingPublication(List.of())).isEmpty();
    }

    private PageResponse<PluginSummaryResponse> ownPage(List<Plugin> plugins,
            Map<Long, Namespace> namespacesById, String keyword, int page, int size) {
        when(namespaces.findByIdIn(anyList())).thenReturn(new ArrayList<>(namespacesById.values()));
        var pluginRepository = mock(PluginRepository.class);
        when(pluginRepository.findVisibleByOwnerId(any(), any())).thenReturn(
                new PageImpl<>(plugins, PageRequest.of(page, size), plugins.size()));
        return new MyPluginAppService(pluginRepository, repository, mock(HiddenPluginQueryRepository.class),
                mock(PluginLifecycleProjectionService.class), mock(NamespaceRepository.class),
                mock(com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy.class))
                .listMyPlugins("user-1", page, size, null, keyword, null, Set.of());
    }

    private void givenListedVersion(Long pluginId, String version, long publishTimestamp) {
        PluginVersion listed = mock(PluginVersion.class);
        when(listed.getId()).thenReturn(500L + pluginId);
        when(listed.getPluginId()).thenReturn(pluginId);
        when(listed.getVersion()).thenReturn(version);
        when(listed.getPublishedAt()).thenReturn(Instant.ofEpochSecond(publishTimestamp));
        when(listed.getStatus()).thenReturn(PluginVersionStatus.PUBLISHED);
        when(versions.findPublishedByPluginIdIn(anyList())).thenReturn(List.of(listed));
        // 摘要版本三件套由生命周期投影写入，投影读的是整页批量版本而不是"仅已上架"。
        when(versions.findByPluginIdIn(anyList())).thenReturn(List.of(listed));
    }

    private Namespace namespace(Long id, String slug, NamespaceStatus status) {
        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(id);
        when(namespace.getSlug()).thenReturn(slug);
        when(namespace.getDisplayName()).thenReturn(slug);
        when(namespace.getStatus()).thenReturn(status);
        return namespace;
    }

    private Plugin plugin(Long id, PluginVisibility visibility, long promptCopyCount) {
        Plugin plugin = mock(Plugin.class);
        when(plugin.getId()).thenReturn(id);
        when(plugin.getSlug()).thenReturn("plugin-" + id);
        when(plugin.getPackageName()).thenReturn("dsh-plugin-" + id);
        when(plugin.getDisplayName()).thenReturn("插件 " + id);
        when(plugin.getSummary()).thenReturn("简介 " + id);
        when(plugin.getOwnerId()).thenReturn("user-" + id);
        when(plugin.getStatus()).thenReturn(PluginStatus.ACTIVE);
        when(plugin.getVisibility()).thenReturn(visibility);
        when(plugin.getPromptCopyCount()).thenReturn(promptCopyCount);
        when(plugin.getActiveAvatarId()).thenReturn("icon-key");
        when(plugin.getUpdatedAt()).thenReturn(Instant.parse("2026-11-15T00:00:00Z"));
        when(plugin.getCreatedBy()).thenReturn("user-" + id);
        when(queryService.avatarUrl("icon-key")).thenReturn(null);
        return plugin;
    }

    private static Set<String> keysOf(Object dto) throws Exception {
        com.fasterxml.jackson.databind.JsonNode json =
                MAPPER.readTree(MAPPER.writeValueAsString(dto));
        Set<String> keys = new HashSet<>();
        json.fieldNames().forEachRemaining(keys::add);
        return keys;
    }
}
