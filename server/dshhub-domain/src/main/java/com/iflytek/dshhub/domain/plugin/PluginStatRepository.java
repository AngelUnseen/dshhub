package com.iflytek.dshhub.domain.plugin;

import java.time.LocalDate;
import java.util.Optional;

/** 去重事件及其日汇总的持久化契约。 */
public interface PluginStatRepository {

    boolean existsByDedupKey(Long pluginId, PluginStatEventType event, String dedupKey);

    PluginStatEvent saveEvent(PluginStatEvent event);

    Optional<PluginStatDaily> findDaily(Long pluginId, LocalDate statDate, PluginStatEventType event);

    PluginStatDaily saveDaily(PluginStatDaily daily);
}
