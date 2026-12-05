package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * {@link PluginLabelRepository} 的 JPA 适配器。
 *
 * <p>唯一键 {@code uq_plugin_label(plugin_id, label_id)} 由库兜底；适配器不吞异常、
 * 也不在仓储里做业务判定，是否重复由调用方先用 {@link #findByPluginIdAndLabelId} 判断。
 */
@Repository
public class JpaPluginLabelRepository implements PluginLabelRepository {

    private final PluginLabelSpringDataRepository springData;

    public JpaPluginLabelRepository(PluginLabelSpringDataRepository springData) {
        this.springData = springData;
    }

    @Override
    public List<PluginLabel> findByPluginId(Long pluginId) {
        return springData.findByPluginId(pluginId);
    }

    @Override
    public List<PluginLabel> findByPluginIdIn(List<Long> pluginIds) {
        if (pluginIds == null || pluginIds.isEmpty()) {
            return List.of();
        }
        return springData.findByPluginIdIn(pluginIds);
    }

    @Override
    public PluginLabel save(PluginLabel link) {
        return springData.save(link);
    }

    @Override
    public Optional<PluginLabel> findByPluginIdAndLabelId(Long pluginId, Long labelId) {
        return springData.findByPluginIdAndLabelId(pluginId, labelId);
    }

    @Override
    public void delete(PluginLabel link) {
        springData.delete(link);
    }
}
