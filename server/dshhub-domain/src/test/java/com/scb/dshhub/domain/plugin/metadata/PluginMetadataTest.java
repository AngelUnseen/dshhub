package com.scb.dshhub.domain.plugin.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link PluginMetadata} 的取值语义：与技能侧同名方法同义，差异只在取数位置
 * （技能读 YAML {@code metadata.*}，插件读 {@code package.json} 的 {@code dsh.*}）。
 */
class PluginMetadataTest {

    private final PluginMetadataParser parser = new PluginMetadataParser();

    @Test
    void displayNameFallsBackThroughOverrideThenPackageFieldThenPackageName() {
        PluginMetadata declared = parser.parse(dsh("displayName", "Hello Plugin"));

        assertThat(declared.displayName()).isEqualTo("Hello Plugin");
        assertThat(declared.withDisplayNameOverride("门户标题").displayName()).isEqualTo("门户标题");
        assertThat(parser.parse(packageJson()).displayName()).isEqualTo("dsh-plugin-hello");
    }

    @Test
    void oversizedOrStaleDisplayNameFallsBackInsteadOfLeaking() {
        Map<String, Object> values = dsh("displayName", "a".repeat(201));

        assertThat(parser.parse(values).displayName()).isEqualTo("dsh-plugin-hello");
    }

    @Test
    void shortDescriptionAndOverviewPreferOverrides() {
        PluginMetadata metadata = parser.parse(packageJson("description", "包内描述"));

        assertThat(metadata.shortDescription()).isEqualTo("包内描述");
        assertThat(metadata.overview()).isNull();

        PluginMetadata presented = metadata.withBody("# README")
                .withPresentation("门户简介", "门户概览", "1.0.0");

        assertThat(presented.shortDescription()).isEqualTo("门户简介");
        assertThat(presented.overview()).isEqualTo("门户概览");
        assertThat(presented.body()).isEqualTo("# README");
        assertThat(presented.presentationInheritedFrom()).isEqualTo("1.0.0");
    }

    @Test
    void overviewFallsBackThroughPackageOverviewThenReadme() {
        PluginMetadata withPackageOverview = parser.parse(dsh("overview", "包内概览"));

        assertThat(withPackageOverview.packageOverview()).isEqualTo("包内概览");
        assertThat(withPackageOverview.overview()).isEqualTo("包内概览");
        assertThat(withPackageOverview.withBody("# README").overview()).isEqualTo("包内概览");

        PluginMetadata readmeOnly = parser.parse(packageJson()).withBody("# README");
        assertThat(readmeOnly.packageOverview()).isNull();
        assertThat(readmeOnly.overview()).isEqualTo("# README");
    }

    @Test
    void blankPresentationValuesAreNormalizedToNull() {
        PluginMetadata presented = parser.parse(packageJson())
                .withBody("  ")
                .withPresentation("  ", " ", null);

        assertThat(presented.body()).isNull();
        assertThat(presented.shortDescriptionOverride()).isNull();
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
                .hasMessageContaining("error.plugin.shortDescription.tooLong");
        assertThatThrownBy(() -> metadata.withPresentation(null, "a".repeat(20_001), null))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.plugin.overview.tooLong");
    }

    @Test
    void updatesAreImmutable() {
        PluginMetadata original = parser.parse(packageJson());

        PluginMetadata updated = original.withBody("# README").withDisplayNameOverride("标题");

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

    @Test
    void newVersionInheritsPortalPresentationFromThePreviousPublishedVersion() {
        PluginMetadata previous = parser.parse(packageJson())
                .withPresentation("门户简介", "门户概览", null);

        PluginMetadata inherited = parser.parse(packageJson()).inheritPresentationFrom(previous, "0.9.0");

        assertThat(inherited.shortDescription()).isEqualTo("门户简介");
        assertThat(inherited.overview()).isEqualTo("门户概览");
        assertThat(inherited.presentationInheritedFrom()).isEqualTo("0.9.0");
    }

    @Test
    void inheritanceStopsWhenThePackageDeclaresItsOwnPresentation() {
        PluginMetadata previous = parser.parse(packageJson())
                .withPresentation("门户简介", "门户概览", null);
        PluginMetadata declared = parser.parse(dsh("overview", "包内概览"));

        assertThat(declared.declaresPresentation()).isTrue();
        assertThat(declared.inheritPresentationFrom(previous, "0.9.0")).isSameAs(declared);
        assertThat(declared.overview()).isEqualTo("包内概览");
    }

    @Test
    void inheritanceIsANoOpWithoutSourceOrWithoutAnyOverride() {
        PluginMetadata current = parser.parse(packageJson());
        PluginMetadata previousWithoutOverrides = parser.parse(packageJson()).withBody("# README");

        assertThat(current.inheritPresentationFrom(null, null)).isSameAs(current);
        assertThat(current.inheritPresentationFrom(previousWithoutOverrides, "0.9.0")).isSameAs(current);
    }

    /** 在 {@code dsh} 对象里追加一个键，模拟包内声明（{@code displayName} / {@code overview}）。 */
    private Map<String, Object> dsh(String key, String value) {
        Map<String, Object> values = packageJson();
        Map<String, Object> dsh = new LinkedHashMap<>(Map.of("bundle", "index.js"));
        dsh.put(key, value);
        values.put("dsh", dsh);
        return values;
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
        values.put("dsh", new LinkedHashMap<>(Map.of("bundle", "index.js")));
        return values;
    }
}
