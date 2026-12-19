package com.scb.dshhub.config;

import com.scb.dshhub.domain.plugin.PluginVisibilityChecker;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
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

    /**
     * 插件包内容校验：与技能侧同一个装配位置。
     *
     * <p>插件包没有可配的扩展名白名单；尺寸上限在解包层由 {@code PluginPublishProperties} 提供，
     * 所以这里只注入解析器。
     */
    @Bean
    public PluginPackageValidator pluginPackageValidator(PluginMetadataParser pluginMetadataParser) {
        return new PluginPackageValidator(pluginMetadataParser);
    }
}
