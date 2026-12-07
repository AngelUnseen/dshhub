package com.scb.dshhub.repository;

import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import com.scb.dshhub.dto.LabelDto;
import com.scb.dshhub.service.LabelDtoProjector;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;

/**
 * 插件标签的批量投影查询（详情页 {@code labels}、市场列表、索引共用）。
 *
 * <p>投影本身走 {@link LabelDtoProjector}，与插件标签读取接口、技能侧同一口径
 * （type 名称 + slug），避免"详情页顺序和标签接口顺序不一样"。
 */
@Repository
public class PluginLabelQueryRepository {
    private final PluginLabelRepository pluginLabelRepository;
    private final LabelDtoProjector labelDtoProjector;

    public PluginLabelQueryRepository(PluginLabelRepository pluginLabelRepository, LabelDtoProjector labelDtoProjector) {
        this.pluginLabelRepository = pluginLabelRepository;
        this.labelDtoProjector = labelDtoProjector;
    }

    public List<LabelDto> findByPluginId(Long pluginId) {
        return labelDtoProjector.project(pluginLabelRepository.findByPluginId(pluginId),
                PluginLabel::getLabelId);
    }

    public Map<Long, List<LabelDto>> findByPluginIds(List<Long> pluginIds) {
        if (pluginIds.isEmpty()) {
            return Map.of();
        }
        return pluginLabelRepository.findByPluginIdIn(pluginIds).stream()
                .collect(Collectors.groupingBy(PluginLabel::getPluginId))
                .entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey,
                        entry -> labelDtoProjector.project(entry.getValue(),
                                PluginLabel::getLabelId)));
    }
}
