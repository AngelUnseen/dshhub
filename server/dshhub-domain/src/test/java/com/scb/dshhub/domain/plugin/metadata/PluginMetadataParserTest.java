package com.scb.dshhub.domain.plugin.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 解析与校验：与技能侧 {@code SkillMetadataParser} 同构——解析、校验、建模在一个类里完成，
 * 错误码取自 T01 冻结集合。
 */
class PluginMetadataParserTest {

    private final PluginMetadataParser parser = new PluginMetadataParser();

    @Test
    void validPackageJsonIsAccepted() {
        PluginMetadata metadata = parser.parse(json("""
                {"name":"@team/bar","version":"1.2.3","dsh":{"bundle":"index.js","icon":"icon.png"},
                 "engines":{"dsh":">=1.0.0"}}
                """));

        assertThat(metadata.name()).isEqualTo("@team/bar");
        assertThat(metadata.version()).isEqualTo("1.2.3");
        assertThat(metadata.enginesDsh()).isEqualTo(">=1.0.0");
        assertThat(metadata.iconPath()).isEqualTo("icon.png");
        assertThat(metadata.coordinate()).isEqualTo("@team/bar@1.2.3");
    }

    @Test
    void missingPackageJsonIsRejectedWithFrozenErrorCode() {
        assertThatThrownBy(() -> parser.parse(new byte[0]))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining(PluginMetadataParser.PACKAGE_JSON_MISSING);
        assertThat(PluginMarketContract.SYNCHRONOUS_ERROR_CODES)
                .contains(PluginMetadataParser.PACKAGE_JSON_MISSING);
    }

    @Test
    void malformedPackageJsonIsRejected() {
        assertThatThrownBy(() -> parser.parse(json("{\"name\":\"x\",")))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining(PluginMetadataParser.PACKAGE_JSON_INVALID);
    }

    @Test
    void nonObjectPackageJsonIsRejected() {
        assertThatThrownBy(() -> parser.parse(json("[1,2,3]")))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining(PluginMetadataParser.PACKAGE_JSON_INVALID);
    }

    @Test
    void illegalPackageNameIsRejected() {
        assertThatThrownBy(() -> parser.parse(json("""
                {"name":"Team/Bar","version":"1.2.3","dsh":{"bundle":"index.js"}}
                """)))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining(PluginMetadataParser.PACKAGE_JSON_INVALID);
    }

    @Test
    void versionRangeInsteadOfExactSemverIsRejected() {
        assertThatThrownBy(() -> parser.parse(json("""
                {"name":"bar","version":"^1.2.3","dsh":{"bundle":"index.js"}}
                """)))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining(PluginMetadataParser.PACKAGE_JSON_INVALID);
        assertThat(parser.isExactSemver("1.2.3")).isTrue();
        assertThat(parser.isExactSemver("1.2.3-beta.1")).isTrue();
        assertThat(parser.isExactSemver("latest")).isFalse();
        assertThat(parser.isExactSemver("1.2")).isFalse();
    }

    @Test
    void missingBundleDeclarationIsRejected() {
        assertThatThrownBy(() -> parser.parse(json("""
                {"name":"bar","version":"1.0.0"}
                """)))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining(PluginMetadataParser.BUNDLE_DECL_MISSING);
        assertThat(PluginMarketContract.SYNCHRONOUS_ERROR_CODES)
                .contains(PluginMetadataParser.BUNDLE_DECL_MISSING);
    }

    @Test
    void extractsNameDescriptionAndVersion() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("name", " @team/bar ");
        values.put("description", " 一句话描述 ");
        values.put("version", "1.2.3");

        PluginMetadata metadata = parser.parse(values);

        assertThat(metadata.name()).isEqualTo("@team/bar");
        assertThat(metadata.description()).isEqualTo("一句话描述");
        assertThat(metadata.version()).isEqualTo("1.2.3");
        assertThat(metadata.body()).isNull();
        assertThat(metadata.displayNameOverride()).isNull();
        assertThat(metadata.shortDescriptionOverride()).isNull();
        assertThat(metadata.overviewOverride()).isNull();
        assertThat(metadata.presentationInheritedFrom()).isNull();
    }

    @Test
    void missingFieldsBecomeNull() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("name", "bar");

        PluginMetadata metadata = parser.parse(values);

        assertThat(metadata.name()).isEqualTo("bar");
        assertThat(metadata.description()).isNull();
        assertThat(metadata.version()).isNull();
    }

    @Test
    void nullAndEmptyInputProduceEmptyFrontmatter() {
        assertThat(parser.parse((Map<String, Object>) null).frontmatter()).isEmpty();
        assertThat(parser.parse(Map.of()).frontmatter()).isEmpty();
        assertThat(parser.parse((Map<String, Object>) null).name()).isNull();
    }

    @Test
    void nonTextualValuesAreNotCoerced() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("name", "bar");
        values.put("version", 1);

        assertThat(parser.parse(values).version()).isNull();
    }

    @Test
    void packageJsonIsCopiedSoLaterMutationCannotLeakIntoTheSnapshot() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("name", "bar");
        values.put("version", "1.0.0");

        PluginMetadata metadata = parser.parse(values);
        values.put("name", "mutated");

        assertThat(metadata.frontmatter()).containsEntry("name", "bar");
        assertThat(metadata.name()).isEqualTo("bar");
    }

    private byte[] json(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
