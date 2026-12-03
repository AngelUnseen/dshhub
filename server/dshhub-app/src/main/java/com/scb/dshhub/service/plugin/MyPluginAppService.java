package com.scb.dshhub.service.plugin;

import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.repository.PluginPageQueryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Assembles the current user's plugin workspace with publication context. */
@Service
public class MyPluginAppService {
    private final PluginPageQueryRepository pages;

    public MyPluginAppService(PluginPageQueryRepository pages) {
        this.pages = pages;
    }

    @Transactional(readOnly = true)
    public PageResponse<PluginSummaryResponse> listMyPlugins(String userId, int page, int size, String keyword) {
        return pages.loadOwnPage(userId, keyword, page, size);
    }
}
