package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.plugin.PluginLabel;
import com.iflytek.dshhub.domain.plugin.PluginLabelRepository;
import java.util.List;
import org.springframework.stereotype.Repository;

/**
 * {@link PluginLabelRepository} 的 JPA 适配器。
 *
 * <p>唯一键 {@code uq_plugin_label(plugin_id, label_id)} 由库兜底；适配器不吞异常，
 * 重复挂载会以约束冲突的形式暴露给调用方（治理端点据此返回 409 而不是静默成功）。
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
    public void delete(Long pluginId, Long labelId) {
        springData.findByPluginId(pluginId).stream()
                .filter(link -> link.getLabelId().equals(labelId))
                .findFirst()
                .ifPresent(springData::delete);
    }
}
