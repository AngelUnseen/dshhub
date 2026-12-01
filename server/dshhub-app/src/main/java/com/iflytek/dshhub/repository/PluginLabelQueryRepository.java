package com.iflytek.dshhub.repository;

import com.iflytek.dshhub.domain.label.LabelDefinition;
import com.iflytek.dshhub.domain.label.LabelDefinitionService;
import com.iflytek.dshhub.domain.plugin.PluginLabel;
import com.iflytek.dshhub.domain.plugin.PluginLabelRepository;
import com.iflytek.dshhub.dto.SkillLabelDto;
import com.iflytek.dshhub.service.LabelLocalizationService;
import java.util.Comparator;
import java.util.List;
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
        List<Long> ids = labels.findByPluginId(pluginId).stream().map(PluginLabel::getLabelId).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        var translations = definitions.listTranslationsByLabelIds(ids);
        return definitions.listByIds(ids).stream()
                .sorted(Comparator.comparingInt(LabelDefinition::getSortOrder).thenComparing(LabelDefinition::getId))
                .map(definition -> new SkillLabelDto(definition.getSlug(), definition.getType().name(),
                        localization.resolveDisplayName(definition.getSlug(),
                                translations.getOrDefault(definition.getId(), List.of()))))
                .toList();
    }
}
