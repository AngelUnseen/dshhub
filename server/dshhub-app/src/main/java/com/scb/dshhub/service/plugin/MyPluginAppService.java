package com.scb.dshhub.service.plugin;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.repository.MyPluginQueryRepository;
import java.util.List;
import java.util.Locale;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/** Assembles the current user's plugin workspace with lifecycle and publication context. */
@Service
public class MyPluginAppService {
    /** Unified dashboard filters, aligned with {@code MySkillAppService.MySkillFilter}. */
    public enum MyPluginFilter {
        ALL,
        PENDING_REVIEW,
        PUBLISHED,
        REJECTED,
        ARCHIVED,
        HIDDEN
    }

    private final PluginRepository pluginRepository;
    private final MyPluginQueryRepository myPluginQueryRepository;

    public MyPluginAppService(PluginRepository pluginRepository, MyPluginQueryRepository myPluginQueryRepository) {
        this.pluginRepository = pluginRepository;
        this.myPluginQueryRepository = myPluginQueryRepository;
    }

    public PageResponse<PluginSummaryResponse> listMyPlugins(String userId,
                                                             int page,
                                                             int size,
                                                             String filter,
                                                             String keyword,
                                                             String namespace,
                                                             java.util.Set<String> platformRoles) {
        MyPluginFilter normalizedFilter = parseFilter(filter);

        Page<Plugin> pluginPage;
        if (normalizedFilter == MyPluginFilter.ALL
                && (keyword == null || keyword.isBlank())
                && (namespace == null || namespace.isBlank())) {
            pluginPage = pluginRepository.findByCreatedBy(userId, PageRequest.of(page, size));
        } else {
            pluginPage = filterPlugins(userId, page, size, normalizedFilter, keyword, namespace);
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

    private Page<Plugin> filterPlugins(String userId,
                                       int page,
                                       int size,
                                       MyPluginFilter filter,
                                       String keyword,
                                       String namespace) {
        List<Plugin> filtered = myPluginQueryRepository.findOwnPlugins(userId, keyword, namespace).stream()
                .filter(plugin -> matchesFilter(plugin, filter))
                .toList();
        return page(filtered, page, size);
    }

    private Page<Plugin> page(List<Plugin> plugins, int page, int size) {
        int normalizedPage = Math.max(page, 0);
        int normalizedSize = size <= 0 ? 10 : Math.min(size, 48);
        int fromIndex = Math.min(normalizedPage * normalizedSize, plugins.size());
        int toIndex = Math.min(fromIndex + normalizedSize, plugins.size());
        return new PageImpl<>(plugins.subList(fromIndex, toIndex), PageRequest.of(normalizedPage, normalizedSize), plugins.size());
    }

    /**
     * Maps the unified dashboard filter onto plugin lifecycle states. DRAFT has no dedicated
     * dashboard filter and therefore only appears in ALL.
     */
    private boolean matchesFilter(Plugin plugin, MyPluginFilter filter) {
        PluginStatus status = plugin.getStatus();
        return switch (filter) {
            case ALL -> true;
            case PENDING_REVIEW -> status == PluginStatus.PENDING;
            case PUBLISHED -> status == PluginStatus.LISTED;
            case REJECTED -> status == PluginStatus.BLOCKED;
            case ARCHIVED -> status == PluginStatus.REMOVED;
            case HIDDEN -> status == PluginStatus.HIDDEN;
        };
    }

    private MyPluginFilter parseFilter(String filter) {
        if (filter == null || filter.isBlank()) {
            return MyPluginFilter.ALL;
        }
        try {
            return MyPluginFilter.valueOf(filter.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return MyPluginFilter.ALL;
        }
    }
}
