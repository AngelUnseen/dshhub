package com.iflytek.dshhub.domain.plugin;

import java.util.List;

/** 举报记录的持久化契约（只记录 + 只读可见）。 */
public interface PluginReportRepository {

    PluginReport save(PluginReport report);

    List<PluginReport> findByPluginId(Long pluginId);
}
