package com.scb.dshhub.service;

import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelDefinitionService;
import com.scb.dshhub.domain.label.LabelTranslation;
import com.scb.dshhub.dto.LabelDto;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

@Service
public class PublicLabelAppService {

    private final LabelDefinitionService labelDefinitionService;
    private final LabelLocalizationService labelLocalizationService;

    public PublicLabelAppService(LabelDefinitionService labelDefinitionService,
                                 LabelLocalizationService labelLocalizationService) {
        this.labelDefinitionService = labelDefinitionService;
        this.labelLocalizationService = labelLocalizationService;
    }

    public List<LabelDto> listVisibleFilters() {
        List<LabelDefinition> definitions = labelDefinitionService.listVisibleFilters();
        Map<Long, List<LabelTranslation>> translationsByLabelId =
                labelDefinitionService.listTranslationsByLabelIds(definitions.stream().map(LabelDefinition::getId).toList());
        return definitions.stream()
                .map(labelDefinition -> toDto(labelDefinition, translationsByLabelId))
                .toList();
    }

    private LabelDto toDto(LabelDefinition labelDefinition,
                           Map<Long, List<LabelTranslation>> translationsByLabelId) {
        return new LabelDto(
                labelDefinition.getSlug(),
                labelDefinition.getType().name(),
                labelLocalizationService.resolveDisplayName(
                        labelDefinition.getSlug(),
                        translationsByLabelId.getOrDefault(labelDefinition.getId(), List.of()))
        );
    }
}
