package com.scb.dshhub.domain.plugin.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 解析器只做键值抽取，不做合法性判断——校验（包名形态、精确 SemVer、{@code dsh.bundle}）
 * 留在 {@code PluginPackageInspector}，因为那里的错误码是冻结契约。
 */
class PluginMetadataParserTest {

    private final PluginMetadataParser parser = new PluginMetadataParser();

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
        assertThat(metadata.summaryOverride()).isNull();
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
    void nullAndEmptyInputProduceEmptyPackageJson() {
        assertThat(parser.parse(null).frontmatter()).isEmpty();
        assertThat(parser.parse(Map.of()).frontmatter()).isEmpty();
        assertThat(parser.parse(null).name()).isNull();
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
}
