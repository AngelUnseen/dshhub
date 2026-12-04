package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.repository.MyPluginQueryRepository;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

class MyPluginAppServiceTest {
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final MyPluginQueryRepository queries = mock(MyPluginQueryRepository.class);
    private final MyPluginAppService service = new MyPluginAppService(plugins, queries);

    @Test
    void unfilteredListPagesDomainObjectsThenEnrichesPublicationState() {
        Plugin plugin = plugin(7L, PluginStatus.PENDING);
        PluginSummaryResponse summary = summary(7L);
        PluginVersion awaiting = mock(PluginVersion.class);
        var pageable = PageRequest.of(1, 10);
        when(plugins.findByCreatedBy("owner", pageable))
                .thenReturn(new PageImpl<>(List.of(plugin), pageable, 21));
        when(queries.getPluginSummaries(List.of(plugin), "owner")).thenReturn(List.of(summary));
        when(queries.getAwaitingPublication(List.of(plugin))).thenReturn(Map.of(7L, awaiting));
        when(awaiting.getVersion()).thenReturn("2.0.0");
        when(awaiting.getPublishError()).thenReturn("publish.failed");

        var page = service.listMyPlugins("owner", 1, 10, null, null, null);

        assertThat(page.items()).containsExactly(summary.withPublication("2.0.0", "publish.failed"));
        assertThat(page.total()).isEqualTo(21);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(10);
        verify(queries, never()).findOwnPlugins(any(), any(), any());
    }

    @Test
    void invalidFilterFallsBackToAll() {
        Plugin plugin = plugin(7L, PluginStatus.BLOCKED);
        var pageable = PageRequest.of(0, 10);
        when(plugins.findByCreatedBy("owner", pageable))
                .thenReturn(new PageImpl<>(List.of(plugin), pageable, 1));
        when(queries.getPluginSummaries(List.of(plugin), "owner")).thenReturn(List.of(summary(7L)));
        when(queries.getAwaitingPublication(List.of(plugin))).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 0, 10, "NOT_A_FILTER", null, null);

        assertThat(page.total()).isEqualTo(1);
        verify(plugins).findByCreatedBy("owner", pageable);
        verify(queries, never()).findOwnPlugins(any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({
            "PENDING_REVIEW, PENDING",
            "PUBLISHED, LISTED",
            "REJECTED, BLOCKED",
            "ARCHIVED, REMOVED",
            "HIDDEN, HIDDEN"
    })
    void unifiedFiltersMapToPluginLifecycleStates(String filter, PluginStatus expected) {
        Plugin matching = plugin(1L, expected);
        Plugin draft = plugin(2L, PluginStatus.DRAFT);
        Plugin other = plugin(3L, expected == PluginStatus.PENDING ? PluginStatus.LISTED : PluginStatus.PENDING);
        when(queries.findOwnPlugins("owner", null, null)).thenReturn(List.of(matching, draft, other));
        when(queries.getPluginSummaries(List.of(matching), "owner")).thenReturn(List.of(summary(1L)));
        when(queries.getAwaitingPublication(List.of(matching))).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 0, 10, filter, null, null);

        assertThat(page.items()).containsExactly(summary(1L));
        assertThat(page.total()).isEqualTo(1);
        verify(queries).findOwnPlugins("owner", null, null);
        verifyNoInteractions(plugins);
    }

    @Test
    void draftAppearsOnlyInAll() {
        Plugin draft = plugin(1L, PluginStatus.DRAFT);
        when(queries.findOwnPlugins("owner", "keyword", "team")).thenReturn(List.of(draft));
        when(queries.getPluginSummaries(List.of(draft), "owner")).thenReturn(List.of(summary(1L)));
        when(queries.getAwaitingPublication(List.of(draft))).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 0, 10, "ALL", "keyword", "team");

        assertThat(page.items()).containsExactly(summary(1L));
        assertThat(page.total()).isEqualTo(1);
        verify(queries).findOwnPlugins("owner", "keyword", "team");
    }

    @Test
    void statusFilterPaginatesFilteredResultAndPreservesTotal() {
        Plugin first = plugin(1L, PluginStatus.LISTED);
        Plugin second = plugin(2L, PluginStatus.LISTED);
        Plugin third = plugin(3L, PluginStatus.LISTED);
        Plugin pending = plugin(4L, PluginStatus.PENDING);
        when(queries.findOwnPlugins("owner", null, null)).thenReturn(List.of(first, second, pending, third));
        when(queries.getPluginSummaries(List.of(second), "owner")).thenReturn(List.of(summary(2L)));
        when(queries.getAwaitingPublication(List.of(second))).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 1, 1, " published ", null, null);

        assertThat(page.items()).containsExactly(summary(2L));
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(1);
        verify(queries).findOwnPlugins("owner", null, null);
    }

    @Test
    void filteredListPreservesEmptyPageTotal() {
        var pageable = PageRequest.of(5, 48);
        when(queries.findOwnPlugins("owner", "keyword", null)).thenReturn(List.of());
        when(queries.getPluginSummaries(List.of(), "owner")).thenReturn(List.of());
        when(queries.getAwaitingPublication(List.of())).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 5, 100, "HIDDEN", "keyword", null);

        assertThat(page.items()).isEmpty();
        assertThat(page.total()).isZero();
        assertThat(page.page()).isEqualTo(5);
        assertThat(page.size()).isEqualTo(48);
        verifyNoInteractions(plugins);
    }

    private Plugin plugin(long id, PluginStatus status) {
        Plugin plugin = mock(Plugin.class);
        when(plugin.getId()).thenReturn(id);
        when(plugin.getStatus()).thenReturn(status);
        return plugin;
    }

    private PluginSummaryResponse summary(long id) {
        return new PluginSummaryResponse(id, "team", "demo-" + id, "dsh-demo-" + id,
                null, null, null, null, null, PluginStatus.PENDING, null, 0L, "PRIVATE", true,
                null, null, null, null);
    }
}
