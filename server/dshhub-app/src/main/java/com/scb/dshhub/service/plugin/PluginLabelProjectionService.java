package com.scb.dshhub.service.plugin;

import com.scb.dshhub.dto.SkillLabelDto;
import com.scb.dshhub.repository.PluginLabelQueryRepository;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Batch label projection for plugin listing responses. */
@Service
public class PluginLabelProjectionService {
    private final PluginLabelQueryRepository labels;

    public PluginLabelProjectionService(PluginLabelQueryRepository labels) {
        this.labels = labels;
    }

    public Map<Long, List<SkillLabelDto>> labelsByPluginIds(List<Long> pluginIds) {
        return labels.findByPluginIds(pluginIds);
    }
}
