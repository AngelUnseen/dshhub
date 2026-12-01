package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.plugin.PluginIndexState;
import com.iflytek.dshhub.domain.plugin.PluginIndexStateRepository;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** {@code plugin_index_state} 的端口实现：只做单行读写，锁语义在 T06 的构建 worker 里。 */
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
    public PluginIndexState save(PluginIndexState state) {
        return springData.save(state);
    }
}
