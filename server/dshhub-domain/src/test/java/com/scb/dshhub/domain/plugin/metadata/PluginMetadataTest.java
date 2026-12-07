package com.scb.dshhub.domain.plugin.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link PluginMetadata} 的取值语义：与技能侧同名方法同义，差异只在读取位置
 * （技能读 YAML {@code metadata.*}，插件读 {@code package.json} 平铺键）。
 */
class PluginMetadataTest {

    private final PluginMetadataParser parser = new PluginMetadataParser();

    @Test
    void displayNameFallsBackThroughOverrideThenPackageFieldThenPackageName() {
        PluginMetadata declared = parser.parse(packageJson("displayName", "Hello Plugin"));

        assertThat(declared.displayName()).isEqualTo("Hello Plugin");
        assertThat(declared.withDisplayNameOverride("门户标题").displayName()).isEqualTo("门户标题");
        assertThat(parser.parse(packageJson()).displayName()).isEqualTo("dsh-plugin-hello");
    }

    @Test
    void oversizedOrStaleDisplayNameFallsBackInsteadOfLeaking() {
        Map<String, Object> values = packageJson("displayName", "a".repeat(201));

        assertThat(parser.parse(values).displayName()).isEqualTo("dsh-plugin-hello");
    }

    @Test
    void summaryAndOverviewPreferOverrides() {
        PluginMetadata metadata = parser.parse(packageJson("description", "包内描述"));

        assertThat(metadata.summary()).isEqualTo("包内描述");
        assertThat(metadata.overview()).isNull();

        PluginMetadata presented = metadata.withReadme("# README")
                .withPresentation("门户简介", "门户概览", "1.0.0");

        assertThat(presented.summary()).isEqualTo("门户简介");
        assertThat(presented.overview()).isEqualTo("门户概览");
        assertThat(presented.body()).isEqualTo("# README");
        assertThat(presented.presentationInheritedFrom()).isEqualTo("1.0.0");
    }

    @Test
    void blankPresentationValuesAreNormalizedToNull() {
        PluginMetadata presented = parser.parse(packageJson())
                .withReadme("  ")
                .withPresentation("  ", " ", null);

        assertThat(presented.body()).isNull();
        assertThat(presented.summaryOverride()).isNull();
        assertThat(presented.overviewOverride()).isNull();
        assertThat(presented.presentationInheritedFrom()).isNull();
    }

    @Test
    void presentationValuesAreLengthCheckedWithPluginMessageKeys() {
        PluginMetadata metadata = parser.parse(packageJson());

        assertThatThrownBy(() -> metadata.withDisplayNameOverride("a".repeat(201)))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.plugin.displayName.tooLong");
        assertThatThrownBy(() -> metadata.withPresentation("a".repeat(201), null, null))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.plugin.summary.tooLong");
        assertThatThrownBy(() -> metadata.withPresentation(null, "a".repeat(20_001), null))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.plugin.overview.tooLong");
    }

    @Test
    void updatesAreImmutable() {
        PluginMetadata original = parser.parse(packageJson());

        PluginMetadata updated = original.withReadme("# README").withDisplayNameOverride("标题");

        assertThat(original.body()).isNull();
        assertThat(original.displayNameOverride()).isNull();
        assertThat(updated.displayName()).isEqualTo("标题");
    }

    @Test
    void enginesAndIconAreProjectedFromPackageJson() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("name", "dsh-plugin-hello");
        values.put("version", "1.0.0");
        values.put("dsh", Map.of("bundle", "index.js", "icon", "assets/icon.svg"));
        values.put("engines", Map.of("dsh", ">=1.0.0"));
        PluginMetadata metadata = parser.parse(values);

        assertThat(metadata.enginesDsh()).isEqualTo(">=1.0.0");
        assertThat(metadata.iconPath()).isEqualTo("assets/icon.svg");
        assertThat(metadata.declaresIcon()).isTrue();
    }

    @Test
    void rootLevelIconIsTheFallbackAndAbsentIconIsNotAnError() {
        Map<String, Object> withRootIcon = packageJson("icon", "fallback.png");

        assertThat(parser.parse(withRootIcon).iconPath()).isEqualTo("fallback.png");
        assertThat(parser.parse(packageJson()).declaresIcon()).isFalse();
        assertThat(parser.parse(packageJson()).enginesDsh()).isNull();
    }

    @Test
    void coordinateCombinesNameAndVersion() {
        assertThat(parser.parse(packageJson()).coordinate()).isEqualTo("dsh-plugin-hello@1.0.0");
    }

    private Map<String, Object> packageJson(String extraKey, String extraValue) {
        Map<String, Object> values = packageJson();
        values.put(extraKey, extraValue);
        return values;
    }

    private Map<String, Object> packageJson() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("name", "dsh-plugin-hello");
        values.put("version", "1.0.0");
        values.put("dsh", Map.of("bundle", "index.js"));
        return values;
    }
}
