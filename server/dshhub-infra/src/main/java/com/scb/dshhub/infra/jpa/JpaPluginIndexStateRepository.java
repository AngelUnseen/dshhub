package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * {@code plugin_index_state} 的端口实现。
 *
 * <p>本类只做单行读写；"读—判断—写"的原子性由 {@link #lockById(short)} 提供行锁，
 * 由调用方（索引 worker）保证在同一个事务内完成。
 */
@Repository
public class JpaPluginIndexStateRepository implements PluginIndexStateRepository {

    private final PluginIndexStateSpringDataRepository springData;

    public JpaPluginIndexStateRepository(PluginIndexStateSpringDataRepository springData) {
        this.springData = springData;
    }

    @Override
    public Optional<PluginIndexState> findById(short id) {
        return springData.findByKey(id);
    }

    @Override
    public Optional<PluginIndexState> lockById(short id) {
        return springData.lockByKey(id);
    }

    @Override
    public PluginIndexState save(PluginIndexState state) {
        return springData.save(state);
    }
}
