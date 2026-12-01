package com.iflytek.dshhub.domain.plugin;

import java.util.List;
import java.util.Optional;

/** 插件版本的持久化契约。 */
public interface PluginVersionRepository {

    Optional<PluginVersion> findById(Long id);

    Optional<PluginVersion> findByPluginIdAndVersion(Long pluginId, String version);

    List<PluginVersion> findByPluginId(Long pluginId);

        /**
         * 一次取多个插件下 {@code status = 'LISTED'} 的版本，按上架时间倒序。
         *
         * <p>语义与 {@code plugin_version.status} 逐字对应：{@code YANKED} / 待审 / 上架中一律不返回，
         * 因此"不返回"就等价于"不可安装"，调用方不需要二次过滤状态。
         */
    List<PluginVersion> findListedByPluginIdIn(List<Long> pluginIds);

    PluginVersion save(PluginVersion version);

    void flush();
}
