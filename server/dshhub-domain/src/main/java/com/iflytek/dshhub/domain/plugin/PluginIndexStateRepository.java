package com.iflytek.dshhub.domain.plugin;

import java.util.Optional;

/** 单行索引状态的持久化契约。 */
public interface PluginIndexStateRepository {

    Optional<PluginIndexState> findById(short id);

    PluginIndexState save(PluginIndexState state);
}
