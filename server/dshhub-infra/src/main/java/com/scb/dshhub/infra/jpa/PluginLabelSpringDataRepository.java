package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.PluginLabel;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * {@code plugin_label} 的 Spring Data 句柄（多对多关联表）。
 *
 * <p>没有独立实体聚合：标签关联是纯关联行，唯一的写入口是治理侧的挂摘端点。
 */
public interface PluginLabelSpringDataRepository extends JpaRepository<PluginLabel, Long> {

    List<PluginLabel> findByPluginId(Long pluginId);

    List<PluginLabel> findByPluginIdIn(Collection<Long> pluginIds);

    Optional<PluginLabel> findByPluginIdAndLabelId(Long pluginId, Long labelId);
}
