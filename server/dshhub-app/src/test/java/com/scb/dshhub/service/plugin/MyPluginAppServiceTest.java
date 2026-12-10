package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.repository.HiddenPluginQueryRepository;
import com.scb.dshhub.repository.MyPluginQueryRepository;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

class MyPluginAppServiceTest {
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final MyPluginQueryRepository queries = mock(MyPluginQueryRepository.class);
    private final HiddenPluginQueryRepository hiddenQueries = mock(HiddenPluginQueryRepository.class);
    private final PluginLifecycleProjectionService projections = mock(PluginLifecycleProjectionService.class);
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final PluginOwnerAccessPolicy ownerAccess = mock(PluginOwnerAccessPolicy.class);
    private final MyPluginAppService service =
            new MyPluginAppService(plugins, queries, hiddenQueries, projections, namespaces, ownerAccess);

    @Test
    void unfilteredListUsesOwnerIdFastPathAndEnrichesPublicationState() {
        Plugin plugin = plugin(7L, PluginStatus.ACTIVE, false);
        PluginSummaryResponse summary = summary(7L);
        PluginVersion awaiting = mock(PluginVersion.class);
        var pageable = PageRequest.of(1, 10);
        when(plugins.findByOwnerId("owner", pageable))
                .thenReturn(new PageImpl<>(List.of(plugin), pageable, 21));
        when(queries.getPluginSummaries(List.of(plugin), "owner")).thenReturn(List.of(summary));
        when(queries.getAwaitingPublication(List.of(plugin))).thenReturn(Map.of(7L, awaiting));
        when(awaiting.getVersion()).thenReturn("2.0.0");
        when(awaiting.getPublishError()).thenReturn("publish.failed");

        var page = service.listMyPlugins("owner", 1, 10);

        assertThat(page.items()).containsExactly(
                summary.withPublication("2.0.0", "publish.failed")
                        .withManagementState(new PluginSummaryResponse.ManagementState(false)));
        assertThat(page.total()).isEqualTo(21);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(10);
        verify(queries, never()).findOwnPlugins(any(), any(), any());
    }

    @Test
    void invalidFilterFallsBackToAll() {
        Plugin plugin = plugin(7L, PluginStatus.ACTIVE, false);
        var pageable = PageRequest.of(0, 10);
        when(plugins.findByOwnerId("owner", pageable))
                .thenReturn(new PageImpl<>(List.of(plugin), pageable, 1));
        when(queries.getPluginSummaries(List.of(plugin), "owner")).thenReturn(List.of(summary(7L)));
        when(queries.getAwaitingPublication(List.of(plugin))).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 0, 10, "NOT_A_FILTER", Set.of());

        assertThat(page.total()).isEqualTo(1);
        verify(plugins).findByOwnerId("owner", pageable);
        verify(queries, never()).findOwnPlugins(any(), any(), any());
    }

    @Test
    void pendingReviewUsesDedicatedDatabasePage() {
        var pageable = PageRequest.of(0, 10);
        Plugin pending = plugin(1L, PluginStatus.ACTIVE, false);
        when(queries.findPendingPlugins("owner", null, null, pageable))
                .thenReturn(new PageImpl<>(List.of(pending), pageable, 1));
        when(queries.getPluginSummaries(List.of(pending), "owner")).thenReturn(List.of(summary(1L)));
        when(queries.getAwaitingPublication(List.of(pending))).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 0, 10, "PENDING_REVIEW", Set.of());

        assertThat(page.total()).isEqualTo(1);
        verify(queries).findPendingPlugins("owner", null, null, pageable);
        verify(queries, never()).findOwnPlugins(any(), any(), any());
    }

    @Test
    void hiddenRequiresSuperAdminAndUsesSeparateSummary() {
        var pageable = PageRequest.of(0, 10);
        Plugin hidden = plugin(1L, PluginStatus.ACTIVE, true, true);
        when(hiddenQueries.search(null, null, pageable))
                .thenReturn(new PageImpl<>(List.of(hidden), pageable, 1));
        when(queries.getHiddenPluginSummaries(List.of(hidden))).thenReturn(List.of(summary(1L)));

        var denied = service.listMyPlugins("owner", 0, 10, "HIDDEN", null, null, Set.of("USER"));
        assertThat(denied.items()).isEmpty();
        assertThat(denied.total()).isZero();
        verify(hiddenQueries, never()).search(any(), any(), any());

        var allowed = service.listMyPlugins("owner", 0, 10, "HIDDEN", null, null, Set.of("SUPER_ADMIN"));
        assertThat(allowed.items()).containsExactly(summary(1L));
        verify(queries, never()).getAwaitingPublication(anyList());
    }

    @ParameterizedTest
    @CsvSource({"PUBLISHED", "REJECTED"})
    void filtersUseLifecycleProjection(String filter) {
        Plugin matching = plugin(1L, PluginStatus.ACTIVE, false, true);
        Plugin other = plugin(2L, PluginStatus.ACTIVE, false, true);
        when(queries.findOwnPlugins("owner", null, null)).thenReturn(List.of(matching, other));
        when(projections.projectForOwnerSummary(matching)).thenReturn("PUBLISHED".equals(filter)
                ? projection("PUBLISHED", null) : projection(null, "REJECTED"));
        when(projections.projectForOwnerSummary(other)).thenReturn(projection(null, "SCAN_PASSED"));
        when(queries.getAwaitingPublication(List.of(matching, other))).thenReturn(Map.of());
        when(queries.getPluginSummaries(List.of(matching), "owner")).thenReturn(List.of(summary(1L)));
        when(queries.getAwaitingPublication(List.of(matching))).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 0, 10, filter, Set.of());

        assertThat(page.items()).containsExactly(managed(1L));
        assertThat(page.total()).isEqualTo(1);
        verify(queries).findOwnPlugins("owner", null, null);
    }

    @Test
    void allInMemoryPathExcludesHiddenButKeepsArchived() {
        Plugin hidden = plugin(1L, PluginStatus.ACTIVE, true, true);
        Plugin hiddenOnly = plugin(2L, PluginStatus.ACTIVE, true);
        Plugin archived = plugin(3L, PluginStatus.ARCHIVED, false);
        Plugin visible = plugin(4L, PluginStatus.ACTIVE, false);
        when(visible.getSlug()).thenReturn("dsh-keyword");
        when(archived.getSlug()).thenReturn("dsh-keyword-legacy");
        when(queries.findOwnPlugins("owner", "keyword", null))
                .thenReturn(List.of(hidden, hiddenOnly, archived, visible));
        when(queries.getAwaitingPublication(List.of(hidden, hiddenOnly, archived, visible))).thenReturn(Map.of());
        when(queries.getPluginSummaries(List.of(archived, visible), "owner"))
                .thenReturn(List.of(summary(3L), summary(4L)));
        when(queries.getAwaitingPublication(List.of(archived, visible))).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 0, 10, "ALL", "keyword", null, Set.of());

        // ALL 含归档，与不带关键词的 ALL 快查询同口径：搜索不应让归档项消失。
        assertThat(page.items()).containsExactly(managed(3L), managed(4L));
        assertThat(page.total()).isEqualTo(2);
    }

    @Test
    void lifecycleFiltersStillExcludeArchivedPlugins() {
        Plugin archived = plugin(1L, PluginStatus.ARCHIVED, false, true);
        Plugin published = plugin(2L, PluginStatus.ACTIVE, false, true);
        when(queries.findOwnPlugins("owner", null, null)).thenReturn(List.of(archived, published));
        when(projections.projectForOwnerSummary(published)).thenReturn(projection("PUBLISHED", null));
        when(queries.getAwaitingPublication(List.of(archived, published))).thenReturn(Map.of());
        when(queries.getPluginSummaries(List.of(published), "owner")).thenReturn(List.of(summary(2L)));
        when(queries.getAwaitingPublication(List.of(published))).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 0, 10, "PUBLISHED", Set.of());

        assertThat(page.items()).containsExactly(managed(2L));
        assertThat(page.total()).isEqualTo(1);
    }

    @Test
    void keywordMatchesSlugButNeverTheNpmPackageName() {
        Plugin onlyPackageMatches = plugin(1L, PluginStatus.ACTIVE, false);
        when(onlyPackageMatches.getPackageName()).thenReturn("dsh-only-package");
        when(onlyPackageMatches.getSlug()).thenReturn("owned");
        Plugin slugMatches = plugin(2L, PluginStatus.ACTIVE, false);
        when(slugMatches.getSlug()).thenReturn("dsh-keyword");
        when(projections.projectForOwnerSummary(slugMatches)).thenReturn(projection(null, null));
        when(queries.findOwnPlugins("owner", "dsh-", null))
                .thenReturn(List.of(onlyPackageMatches, slugMatches));
        when(queries.getAwaitingPublication(List.of(onlyPackageMatches, slugMatches))).thenReturn(Map.of());
        when(queries.getPluginSummaries(List.of(slugMatches), "owner")).thenReturn(List.of(summary(2L)));
        when(queries.getAwaitingPublication(List.of(slugMatches))).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 0, 10, "ALL", "dsh-", null, Set.of());

        // 与市场同口径：包名不参与检索，slug / 显示名 / 简介仍可检索。
        assertThat(page.items()).containsExactly(managed(2L));
        assertThat(page.total()).isEqualTo(1);
    }

    @Test
    void archivedFilterWinsOverHiddenFlag() {
        Plugin archived = plugin(1L, PluginStatus.ARCHIVED, true);
        Plugin visible = plugin(2L, PluginStatus.ACTIVE, false, true);
        when(queries.findOwnPlugins("owner", null, null)).thenReturn(List.of(archived, visible));
        when(queries.getAwaitingPublication(List.of(archived, visible))).thenReturn(Map.of());
        when(queries.getPluginSummaries(List.of(archived), "owner")).thenReturn(List.of(summary(1L)));
        when(queries.getAwaitingPublication(List.of(archived))).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 0, 10, "ARCHIVED", Set.of());

        assertThat(page.items()).containsExactly(managed(1L));
        assertThat(page.total()).isEqualTo(1);
        verify(projections, never()).projectForOwnerSummary(any());
    }

    @Test
    void formerTeamMemberIsProjectedReadOnlyOnTheOwnerWorkspace() {
        Plugin plugin = plugin(7L, PluginStatus.ACTIVE, false);
        var pageable = PageRequest.of(0, 10);
        when(plugins.findByOwnerId("owner", pageable))
                .thenReturn(new PageImpl<>(List.of(plugin), pageable, 1));
        when(queries.getPluginSummaries(List.of(plugin), "owner")).thenReturn(List.of(summary(7L)));
        when(queries.getAwaitingPublication(List.of(plugin))).thenReturn(Map.of());
        when(ownerAccess.isReadOnly(plugin, "owner", Set.of())).thenReturn(true);

        var page = service.listMyPlugins("owner", 0, 10);

        assertThat(page.items()).containsExactly(
                summary(7L).withManagementState(new PluginSummaryResponse.ManagementState(true)));
    }

    private PluginLifecycleProjectionService.Projection projection(String publishedStatus, String previewStatus) {
        PluginLifecycleProjectionService.VersionProjection published = publishedStatus == null ? null
                : new PluginLifecycleProjectionService.VersionProjection(1L, "1.0.0", publishedStatus);
        PluginLifecycleProjectionService.VersionProjection preview = previewStatus == null ? null
                : new PluginLifecycleProjectionService.VersionProjection(2L, "2.0.0", previewStatus);
        PluginLifecycleProjectionService.VersionProjection headline = published != null ? published : preview;
        PluginLifecycleProjectionService.ResolutionMode mode = headline == null
                ? PluginLifecycleProjectionService.ResolutionMode.NONE
                : published != null ? PluginLifecycleProjectionService.ResolutionMode.PUBLISHED
                : PluginLifecycleProjectionService.ResolutionMode.OWNER_PREVIEW;
        return new PluginLifecycleProjectionService.Projection(headline, published, preview, mode);
    }

    private Plugin plugin(long id, PluginStatus status, boolean hidden) {
        return plugin(id, status, hidden, false);
    }

    /** listed 对应后端派生的「存在已上架版本」；不再是 status 的一个取值。 */
    private Plugin plugin(long id, PluginStatus status, boolean hidden, boolean listed) {
        Plugin plugin = mock(Plugin.class);
        when(plugin.getId()).thenReturn(id);
        when(plugin.getStatus()).thenReturn(status);
        when(plugin.isHidden()).thenReturn(hidden);
        when(plugin.hasPublishedVersion()).thenReturn(listed);
        return plugin;
    }

    /** 非 HIDDEN 视图都会带上作者工作区投影（默认非只读）。 */
    private PluginSummaryResponse managed(long id) {
        return summary(id).withManagementState(new PluginSummaryResponse.ManagementState(false));
    }

    private PluginSummaryResponse summary(long id) {
        return new PluginSummaryResponse(id, "team", "demo-" + id, "dsh-demo-" + id,
                null, null, null, null, PluginStatus.ACTIVE, null, 0L, "PRIVATE", true,
                null, null, null);
    }
}
