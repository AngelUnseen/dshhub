package com.scb.dshhub.domain.plugin;

import java.util.List;
import java.util.Optional;

/**
 * 插件-标签关联的持久化契约。
 *
 * <p>批量读是索引生成与详情页的必需能力：主标签只能来自
 * {@code plugin_label} ⋈ {@code label_definition}（裁决 D7），
 * <b>不得</b>读 {@link Plugin#getLabelIds()}——它是 {@code @Transient}，生产环境恒为空。
 */
public interface PluginLabelRepository {

    List<PluginLabel> findByPluginId(Long pluginId);

        /** 一次取多个插件的标签关联，避免索引生成对每个插件各查一次（N+1）。 */
    List<PluginLabel> findByPluginIdIn(List<Long> pluginIds);

    /** 单条关联，供幂等挂载与"摘未挂载"判定使用（与技能侧 {@code findBySkillIdAndLabelId} 同形）。 */
    Optional<PluginLabel> findByPluginIdAndLabelId(Long pluginId, Long labelId);

    PluginLabel save(PluginLabel link);

    void delete(PluginLabel link);
}
