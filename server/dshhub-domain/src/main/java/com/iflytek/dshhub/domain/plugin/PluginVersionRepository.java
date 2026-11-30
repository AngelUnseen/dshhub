package com.iflytek.dshhub.domain.plugin;

import java.util.List;
import java.util.Optional;

/** 插件版本的持久化契约。 */
public interface PluginVersionRepository {

    Optional<PluginVersion> findById(Long id);

    Optional<PluginVersion> findByPluginIdAndVersion(Long pluginId, String version);

    List<PluginVersion> findByPluginId(Long pluginId);

    PluginVersion save(PluginVersion version);

    void flush();
}
