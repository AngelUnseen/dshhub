package com.scb.dshhub.repository;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.dto.PluginSummaryResponse;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/** Owner-facing plugin queries and page-bounded lifecycle projections. */
public interface MyPluginQueryRepository {
    Page<Plugin> findOwnPlugins(String userId, PluginStatus filter, String keyword, String namespace, Pageable pageable);

    List<PluginSummaryResponse> getPluginSummaries(List<Plugin> plugins, String userId);

    Map<Long, PluginVersion> getAwaitingPublication(List<Plugin> plugins);
}
