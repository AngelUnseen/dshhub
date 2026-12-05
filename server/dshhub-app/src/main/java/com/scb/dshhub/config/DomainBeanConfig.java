package com.scb.dshhub.config;

import com.scb.dshhub.domain.plugin.PluginVisibilityChecker;
import com.scb.dshhub.domain.skill.SkillVisibilityChecker;
import com.scb.dshhub.domain.skill.metadata.SkillMetadataParser;
import com.scb.dshhub.domain.skill.validation.SkillPackageValidator;
import com.scb.dshhub.domain.suite.bundle.SkillSuiteBundleManifestParser;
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
    public SkillVisibilityChecker skillVisibilityChecker() {
        return new SkillVisibilityChecker();
    }

    @Bean
    public PluginVisibilityChecker pluginVisibilityChecker() {
        return new PluginVisibilityChecker();
    }
}
