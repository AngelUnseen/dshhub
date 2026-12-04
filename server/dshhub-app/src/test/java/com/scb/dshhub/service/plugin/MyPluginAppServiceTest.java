package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.repository.MyPluginQueryRepository;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

class MyPluginAppServiceTest {
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final MyPluginQueryRepository queries = mock(MyPluginQueryRepository.class);
    private final MyPluginAppService service = new MyPluginAppService(plugins, queries);

    @Test
    void unfilteredListPagesDomainObjectsThenEnrichesPublicationState() {
        Plugin plugin = mock(Plugin.class);
        PluginSummaryResponse summary = new PluginSummaryResponse(7L, "team", "demo", "dsh-demo",
                null, null, null, null, null, PluginStatus.PENDING, null, 0L, "PRIVATE", true,
                null, null, null, null);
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
        verify(queries, never()).findOwnPlugins(any(), any(), any(), any(), any());
    }

    @Test
    void filteredListUsesOwnerQueryAndPreservesEmptyPageTotal() {
        var pageable = PageRequest.of(5, 48);
        when(queries.findOwnPlugins("owner", null, "keyword", null, pageable))
                .thenReturn(new PageImpl<>(List.of(), pageable, 2));
        when(queries.getPluginSummaries(List.of(), "owner")).thenReturn(List.of());
        when(queries.getAwaitingPublication(List.of())).thenReturn(Map.of());

        var page = service.listMyPlugins("owner", 5, 100, null, "keyword", null);

        assertThat(page.items()).isEmpty();
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.page()).isEqualTo(5);
        assertThat(page.size()).isEqualTo(48);
        verifyNoInteractions(plugins);
    }
}
