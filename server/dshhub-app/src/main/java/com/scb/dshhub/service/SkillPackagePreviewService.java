package com.scb.dshhub.service;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.skill.metadata.SkillMetadata;
import com.scb.dshhub.domain.skill.metadata.SkillMetadataParser;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.domain.skill.validation.SkillExamplesSummary;
import com.scb.dshhub.domain.skill.validation.SkillPackageValidator;
import com.scb.dshhub.domain.shared.validation.ValidationResult;
import com.scb.dshhub.dto.SkillPackagePreviewResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class SkillPackagePreviewService {
    private final SkillPackageValidator validator;
    private final SkillMetadataParser parser;

    public SkillPackagePreviewService(SkillPackageValidator validator, SkillMetadataParser parser) {
        this.validator = validator;
        this.parser = parser;
    }

    public SkillPackagePreviewResponse preview(List<PackageEntry> entries) {
        ValidationResult validation = validator.validate(entries);
        if (!validation.passed()) {
            throw new DomainBadRequestException("error.skill.publish.package.invalid", String.join(", ", validation.errors()));
        }
        PackageEntry skillMd = entries.stream().filter(entry -> "SKILL.md".equals(entry.path())).findFirst()
                .orElseThrow(() -> new DomainBadRequestException("error.skill.publish.skillMd.notFound"));
        SkillMetadata metadata = parser.parse(new String(skillMd.content(), StandardCharsets.UTF_8));
        SkillExamplesSummary examples = SkillExamplesSummary.recognize(entries);
        return new SkillPackagePreviewResponse(metadata.name(),
                metadata.displayName(),
                metadata.description(),
                metadata.shortDescription(),
                metadata.packageOverview(),
                metadata.version(),
                examples.status(),
                examples.count());
    }
}
