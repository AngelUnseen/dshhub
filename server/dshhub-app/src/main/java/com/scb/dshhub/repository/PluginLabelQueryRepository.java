package com.scb.dshhub.repository;

import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelDefinitionService;
import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import com.scb.dshhub.dto.SkillLabelDto;
import com.scb.dshhub.service.LabelLocalizationService;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;

@Repository
public class PluginLabelQueryRepository {
    private final PluginLabelRepository labels;
    private final LabelDefinitionService definitions;
    private final LabelLocalizationService localization;

    public PluginLabelQueryRepository(PluginLabelRepository labels, LabelDefinitionService definitions,
                                      LabelLocalizationService localization) {
        this.labels = labels;
        this.definitions = definitions;
        this.localization = localization;
    }

    public List<SkillLabelDto> findByPluginId(Long pluginId) {
        return projectLabels(labels.findByPluginId(pluginId)).getOrDefault(pluginId, List.of());
    }

    public Map<Long, List<SkillLabelDto>> findByPluginIds(List<Long> pluginIds) {
        return pluginIds.isEmpty() ? Map.of() : projectLabels(labels.findByPluginIdIn(pluginIds));
    }

    private Map<Long, List<SkillLabelDto>> projectLabels(List<PluginLabel> assignments) {
        List<Long> ids = assignments.stream().map(PluginLabel::getLabelId).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        var translations = definitions.listTranslationsByLabelIds(ids);
        var definitionsById = definitions.listByIds(ids).stream()
                .collect(Collectors.toMap(LabelDefinition::getId, definition -> definition));
        return assignments.stream()
                .filter(assignment -> definitionsById.containsKey(assignment.getLabelId()))
                .collect(Collectors.groupingBy(PluginLabel::getPluginId, Collectors.collectingAndThen(
                        Collectors.toList(),
                        pluginAssignments -> pluginAssignments.stream()
                                .map(assignment -> definitionsById.get(assignment.getLabelId()))
                                .sorted(Comparator.comparingInt(LabelDefinition::getSortOrder)
                                        .thenComparing(LabelDefinition::getId))
                                .map(definition -> new SkillLabelDto(definition.getSlug(), definition.getType().name(),
                                        localization.resolveDisplayName(definition.getSlug(),
                                                translations.getOrDefault(definition.getId(), List.of()))))
                                .toList())));
    }
}
