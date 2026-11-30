package com.iflytek.dshhub.domain.plugin;

import java.util.List;

/** 插件-标签关联的持久化契约。 */
public interface PluginLabelRepository {

    List<PluginLabel> findByPluginId(Long pluginId);

    PluginLabel save(PluginLabel link);

    void delete(Long pluginId, Long labelId);
}
