package com.scb.dshhub.domain.plugin.index;

import java.util.Optional;

/** 单行索引状态的持久化契约。 */
public interface PluginIndexStateRepository {

    Optional<PluginIndexState> findById(short id);

        /**
         * 以悲观写锁读取单行状态（{@code SELECT ... FOR UPDATE}），索引 worker 认领时用。
         *
         * <p>为什么必须有锁：{@code UPDATE ... WHERE dirty AND lease expired} 的互斥性依赖
         * "读—判断—写"在同一个行锁内完成；没有行锁时两个副本可能同时读到过期租约并各自认领
         * 同一代，产出两份不同的 {@code v{n}.json}。
         */
    Optional<PluginIndexState> lockById(short id);

    PluginIndexState save(PluginIndexState state);
}
