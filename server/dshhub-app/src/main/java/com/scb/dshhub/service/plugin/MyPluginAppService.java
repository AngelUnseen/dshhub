package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.repository.MyPluginQueryRepository;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Assembles the current user's plugin workspace with lifecycle and publication context. */
@Service
public class MyPluginAppService {
    private final PluginRepository pluginRepository;
    private final MyPluginQueryRepository myPluginQueryRepository;

    public MyPluginAppService(PluginRepository pluginRepository, MyPluginQueryRepository myPluginQueryRepository) {
        this.pluginRepository = pluginRepository;
        this.myPluginQueryRepository = myPluginQueryRepository;
    }

    public PageResponse<PluginSummaryResponse> listMyPlugins(String userId, int page, int size, PluginStatus filter, String keyword, String namespace) {
        var pageable = PageRequest.of(Math.max(page, 0), size <= 0 ? 10 : Math.min(size, 48));
        Page<Plugin> pluginPage;
        if (filter == null && (keyword == null || keyword.isBlank()) && (namespace == null || namespace.isBlank())) {
            pluginPage = pluginRepository.findByCreatedBy(userId, pageable);
        } else {
            pluginPage = myPluginQueryRepository.findOwnPlugins(userId, filter, keyword, namespace, pageable);
        }

        List<PluginSummaryResponse> items = myPluginQueryRepository.getPluginSummaries(pluginPage.getContent(), userId);
        var awaitingVersions = myPluginQueryRepository.getAwaitingPublication(pluginPage.getContent());
        items = items.stream().map(item -> {
            var awaiting = awaitingVersions.get(item.id());
            return item.withPublication(awaiting == null ? null : awaiting.getVersion(),
                    awaiting == null ? null : awaiting.getPublishError());
        }).toList();
        return new PageResponse<>(items, pluginPage.getTotalElements(), pluginPage.getNumber(), pluginPage.getSize());
    }
}
