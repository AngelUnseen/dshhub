package com.scb.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.controller.portal.PluginSearchController;
import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelType;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.namespace.NamespaceService;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.service.plugin.MyPluginAppService;
import com.scb.dshhub.service.plugin.PluginLabelProjectionService;
import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.user.UserAccountRepository;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.dto.LabelDto;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.search.SearchResult;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginOwnerDisplayNames;
import com.scb.dshhub.service.plugin.PluginQueryService;
import com.scb.dshhub.service.plugin.PluginSearchAppService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PluginMarketLabelFilterTest {

    @Test
    void filtersBySharedVisibleLabelBeforePaginationWithoutIncludingPrivatePlugins() throws Exception {
        Configuration hibernate = new Configuration()
                .addAnnotatedClass(Plugin.class)
                .addAnnotatedClass(Namespace.class)
                .addAnnotatedClass(PluginLabel.class)
                .addAnnotatedClass(LabelDefinition.class)
                // 分页摘要会顺带读待审可见范围：原生 SQL 直接 join `review_task` / `plugin_version`，
                // 实体单元里不映射这两张表，H2 就会报 "Table REVIEW_TASK not found"。
                .addAnnotatedClass(ReviewTask.class)
                .addAnnotatedClass(PluginVersion.class)
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                // 与 application-test.yml 同一套 H2 兼容参数：PluginVersion 的两个 jsonb 列
                // 在纯 H2 下建表会失败（"Unknown data type: JSONB"），而 hbm2ddl 默认吞掉 DDL 错误，
                // 表现为后面原生 join 报 "Table plugin_version not found"。
                .setProperty("hibernate.connection.url",
                        "jdbc:h2:mem:plugin-market-label-filter;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"
                        + ";DEFAULT_NULL_ORDERING=HIGH;INIT=CREATE DOMAIN IF NOT EXISTS JSONB AS JSON"
                        + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop");
        try (var factory = hibernate.buildSessionFactory(); var session = factory.openSession()) {
            var transaction = session.beginTransaction();
            var sample = new Namespace("sample", "Sample", "owner");
            session.persist(sample);
            var first = listedPlugin("first", PluginVisibility.PUBLIC);
            var matching = listedPlugin("matching", PluginVisibility.PUBLIC);
            var hidden = listedPlugin("private", PluginVisibility.PRIVATE);
            session.persist(first);
            session.persist(matching);
            session.persist(hidden);
            var visibleLabel = new LabelDefinition("colorful", LabelType.RECOMMENDED, true, 1, "owner");
            var hiddenLabel = new LabelDefinition("hidden", LabelType.RECOMMENDED, false, 2, "owner");
            var secondVisibleLabel = new LabelDefinition("classic", LabelType.RECOMMENDED, true, 3, "owner");
            session.persist(visibleLabel);
            session.persist(hiddenLabel);
            session.persist(secondVisibleLabel);
            session.persist(new PluginLabel(matching.getId(), visibleLabel.getId(), "owner"));
            session.persist(new PluginLabel(hidden.getId(), visibleLabel.getId(), "owner"));
            session.persist(new PluginLabel(first.getId(), hiddenLabel.getId(), "owner"));
            session.persist(new PluginLabel(first.getId(), secondVisibleLabel.getId(), "owner"));
            transaction.commit();

            NamespaceRepository namespaces = mock(NamespaceRepository.class);
            Namespace namespace = mock(Namespace.class);
            when(namespace.getId()).thenReturn(1L);
            when(namespace.getSlug()).thenReturn("sample");
            when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
            var namespaceService = mock(NamespaceService.class);
            when(namespaceService.getNamespaceBySlugForRead(eq("sample"), any(), any())).thenReturn(namespace);
            when(namespaces.findByIdIn(anyList())).thenReturn(List.of(namespace));
            var query = mock(PluginQueryService.class);
            var labels = mock(PluginLabelQueryRepository.class);
            when(labels.findByPluginIds(List.of(matching.getId()))).thenReturn(Map.of(
                    matching.getId(), List.of(new LabelDto("colorful", "RECOMMENDED", "Colorful"))));
            var versions = mock(PluginVersionRepository.class);
            var published = mock(PluginVersion.class);
            when(published.getId()).thenReturn(91L);
            when(published.getPluginId()).thenReturn(matching.getId());
            when(published.getVersion()).thenReturn("1.2.3");
            when(published.getStatus()).thenReturn(PluginVersionStatus.PUBLISHED);
            when(published.getPublishedAt()).thenReturn(Instant.ofEpochSecond(1_800_000_000L));
            when(versions.findPublishedByPluginIdIn(anyList())).thenAnswer(invocation -> {
                var pluginIds = (java.util.List<Long>) invocation.getArgument(0);
                return pluginIds.contains(published.getPluginId()) ? List.of(published) : List.of();
            });
            // 摘要里的版本三件套由整页投影读「全部版本」得出，与筛选判定用的同一份数据。
            when(versions.findByPluginIdIn(anyList())).thenAnswer(invocation -> {
                var pluginIds = (java.util.List<Long>) invocation.getArgument(0);
                return pluginIds.contains(published.getPluginId()) ? List.of(published) : List.of();
            });
            when(versions.findByPluginId(any())).thenReturn(List.of());
            when(versions.findAwaitingPublicationByPluginIdIn(anyList())).thenReturn(List.of());
            when(namespaces.findBySlug("sample")).thenReturn(java.util.Optional.of(namespace));
            var plugins = mock(PluginRepository.class);
            when(plugins.findByIdIn(anyList())).thenAnswer(invocation ->
                    session.createQuery("select p from Plugin p where p.id in :ids", Plugin.class)
                            .setParameter("ids", invocation.getArgument(0)).getResultList());
            var responses = new ApiResponseFactory(new StaticMessageSource(),
                    Clock.systemUTC(), mock(RequestIdAccessor.class));
            var mvc = MockMvcBuilders.standaloneSetup(new PluginSearchController(
                    new PluginSearchAppService(
                            new PostgresPluginFullTextQueryService(session, namespaces,
                                    mock(PluginVersionRepository.class), new PluginNamespaceContexts()),
                            namespaceService, mock(RbacService.class), plugins, namespaces,
                            versions, query,
                            new PluginNamespaceContexts(), mock(PluginOwnerDisplayNames.class)), new PluginLabelProjectionService(labels), responses))
                    .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                    .build();

            for (String path : List.of("/api/web/plugins")) {
                mvc.perform(get(path).param("namespace", "sample").param("label", " COLORFUL ").param("size", "1"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                        .andExpect(jsonPath("$.data.page").value(0))
                        .andExpect(jsonPath("$.data.size").value(1))
                        .andExpect(jsonPath("$.data.items[0].slug").value("matching"))
                        // id 按 PluginSummaryResponse 契约随市场条目下发（平台治理端点按 id 寻址）。
                        .andExpect(jsonPath("$.data.items[0].id").isNumber())
                        .andExpect(jsonPath("$.data.items[0].publishedVersion.id").value(91))
                        .andExpect(jsonPath("$.data.items[0].publishedVersion.status").value("PUBLISHED"))
                        .andExpect(jsonPath("$.data.items[0].publishedVersion.version").value("1.2.3"))
                        .andExpect(jsonPath("$.data.items[0].labels").doesNotHaveJsonPath());
                mvc.perform(get(path).param("label", "colorful", "classic").param("size", "1").param("sortBy", "copyCount"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                        .andExpect(jsonPath("$.data.items.length()").value(1))
                        .andExpect(jsonPath("$.data.items[0].slug").value("first"));
                // 市场关键词不再匹配 npm 包名：`dsh-` 只出现在 packageName 上，应 0 命中。
                mvc.perform(get(path).param("q", "dsh-"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
                // slug / 显示名 / 简介仍可检索。
                mvc.perform(get(path).param("q", "matching"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                        .andExpect(jsonPath("$.data.items[0].slug").value("matching"));
                mvc.perform(get(path).param("label", "colorful").param("include", "labels")
                                .param("page", "invalid").param("size", "-1"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.items[0].labels[0].slug").value("colorful"));
            }
            mvc.perform(get("/api/web/plugins").param("label", "hidden"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
            mvc.perform(get("/api/web/plugins"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2));

            var alternateSearch = new PluginSearchAppService(
                    criteria -> new SearchResult(List.of(matching.getId(), hidden.getId(), first.getId()), 2,
                            criteria.page(), criteria.size()),
                    namespaceService, mock(RbacService.class), plugins, namespaces,
                            mock(PluginVersionRepository.class), query,
                            new PluginNamespaceContexts(), mock(PluginOwnerDisplayNames.class));
            var alternatePage = alternateSearch.search(null, null, "newest", 0, 20, List.of(), null, Map.of());
            assertThat(alternatePage.items()).extracting(PluginSummaryResponse::slug)
                    .containsExactly("matching", "first");
            assertThat(alternatePage.total()).isEqualTo(2);
            var domainPlugins = new org.springframework.data.jpa.repository.support.JpaRepositoryFactory(session)
                    .getRepository(com.scb.dshhub.infra.jpa.JpaPluginRepository.class);
            var firstOwnPage = domainPlugins.findByCreatedBy("owner", org.springframework.data.domain.PageRequest.of(0, 1));
            var secondOwnPage = domainPlugins.findByCreatedBy("owner", org.springframework.data.domain.PageRequest.of(1, 1));
            assertThat(firstOwnPage.getTotalElements()).isEqualTo(3);
            assertThat(secondOwnPage.getContent()).hasSize(1).doesNotContainAnyElementsOf(firstOwnPage.getContent());
            assertThat(domainPlugins.findByCreatedBy("someone-else",
                    org.springframework.data.domain.PageRequest.of(0, 10)).getTotalElements()).isZero();
            var workspace = new JpaMyPluginQueryRepository(session, namespaces, versions,
                    new PluginNamespaceContexts(), query,
                    new PluginOwnerDisplayNames(mock(UserAccountRepository.class)),
                    new com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService(
                            versions, mock(com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository.class),
                            new com.fasterxml.jackson.databind.ObjectMapper()));
            // 「我的插件」同样不检索 npm 包名：`dsh-` 只出现在 packageName 上，应 0 命中。
            assertThat(workspace.findOwnPlugins("owner", "dsh-", null)).isEmpty();
            assertThat(workspace.findOwnPlugins("someone-else", "match", null)).isEmpty();
            assertThat(workspace.findOwnPlugins("owner", "MATCHING", null))
                    .extracting(Plugin::getSlug).containsExactly("matching");
            var morePlugins = session.beginTransaction();
            var other = new Namespace("other", "Other", "owner");
            session.persist(other);
            var otherListed = new Plugin(other.getId(), "other", "dsh-other", "owner", PluginVisibility.PUBLIC);
            otherListed.pointToLatestVersion(1L);
            session.persist(otherListed);
            session.persist(new Plugin(sample.getId(), "pending", "dsh-pending", "owner", PluginVisibility.PUBLIC));
            var anotherOwner = new Plugin(sample.getId(), "unowned", "dsh-unowned", "someone-else", PluginVisibility.PUBLIC);
            anotherOwner.pointToLatestVersion(1L);
            session.persist(anotherOwner);
            morePlugins.commit();

            // 仓储不再承担状态筛选：OWN_FILTER 里没有 status / latest_version_id 条件，
            // 尚无上架版本的「pending」也会一并带回，是否展示由应用服务按统一 filter 判定。
            assertThat(workspace.findOwnPlugins("owner", null, namespace.getId()))
                    .extracting(Plugin::getSlug)
                    .contains("matching", "first", "pending");
            var workspaceService = new MyPluginAppService(domainPlugins, workspace,
                    mock(HiddenPluginQueryRepository.class),
                    new com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService(versions,
                            mock(com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository.class),
                            new com.fasterxml.jackson.databind.ObjectMapper()), namespaces,
                    mock(com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy.class));
            assertThat(workspaceService.listMyPlugins("owner", 0, 20, "PUBLISHED", null, "sample", Set.of()).items())
                    .allMatch(item -> item.status() == PluginStatus.ACTIVE && item.publishedVersion() != null);
            assertThat(workspace.findOwnPlugins("owner", null, -1L)).isEmpty();
            assertThat(workspace.findOwnPlugins("owner", "%", null)).isEmpty();
        }
    }

    private static Plugin listedPlugin(String slug, PluginVisibility visibility) {
        Plugin plugin = new Plugin(1L, slug, "dsh-" + slug, "owner", visibility);
        plugin.pointToLatestVersion(1L);
        return plugin;
    }
}
