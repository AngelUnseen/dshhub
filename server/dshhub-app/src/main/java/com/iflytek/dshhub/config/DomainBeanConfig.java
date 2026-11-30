package com.iflytek.dshhub.config;

import com.iflytek.dshhub.domain.skill.VisibilityChecker;
import com.iflytek.dshhub.domain.skill.metadata.SkillMetadataParser;
import com.iflytek.dshhub.domain.skill.validation.SkillPackageValidator;
import com.iflytek.dshhub.domain.suite.bundle.SkillSuiteBundleManifestParser;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Wires application-level Spring beans that adapt configurable infrastructure into domain-facing
 * ports.
 */
@Configuration
public class DomainBeanConfig {

    @Bean
    public Clock utcClock() {
        return Clock.systemUTC();
    }

    @Bean
    public SkillMetadataParser skillMetadataParser() {
        return new SkillMetadataParser();
    }

    @Bean
    public SkillSuiteBundleManifestParser skillSuiteBundleManifestParser() {
        return new SkillSuiteBundleManifestParser();
    }

    @Bean
    public SkillPackageValidator skillPackageValidator(SkillMetadataParser skillMetadataParser,
                                                       SkillPublishProperties skillPublishProperties) {
        return new SkillPackageValidator(
                skillMetadataParser,
                skillPublishProperties.getMaxFileCount(),
                skillPublishProperties.getMaxSingleFileSize(),
                skillPublishProperties.getMaxPackageSize(),
                skillPublishProperties.getAllowedFileExtensions()
        );
    }

    @Bean
    public VisibilityChecker visibilityChecker() {
        return new VisibilityChecker();
    }
}
