package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 图标预检的共用规则：声明 → 定位 → 校验。
 *
 * <p>用真实的归档与校验实现，只断言行为：同一个包从 ZIP 还是 Git 进来，结论必须一致。
 */
class PluginIconPrecheckTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 0};

    private final PluginIconPrecheck precheck =
            new PluginIconPrecheck(new PluginPackageInspector());

    private static PluginMetadata metadata(String iconPath) {
        Map<String, Object> frontmatter = iconPath == null
                ? Map.of()
                : Map.of("dsh", Map.of("icon", iconPath));
        return new PluginMetadata("@team/demo", "demo", "1.0.0", null, frontmatter);
    }

    @Test
    @DisplayName("未声明图标：直接放行，不报错")
    void undeclaredIconPasses() {
        List<PackageEntry> archive = List.of();

        assertThatCode(() -> precheck.requireValid(archive, metadata(null))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("声明了图标且文件合格：按声明路径命中即放行")
    void declaredIconFoundPasses() {
        List<PackageEntry> archive = List.of(entry("assets/logo.png", PNG));

        assertThatCode(() -> precheck.requireValid(archive, metadata("assets/logo.png")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("声明路径带 ./ 前缀：规范化后仍能命中")
    void declaredIconWithDotPrefixPasses() {
        List<PackageEntry> archive = List.of(entry("assets/logo.png", PNG));

        assertThatCode(() -> precheck.requireValid(archive, metadata("./assets/logo.png")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("声明了图标但包内缺失：400 PLUGIN_VALIDATION_ICON_INVALID")
    void declaredIconMissingIsRejected() {
        List<PackageEntry> archive = List.of(
                entry("README.md", "x".getBytes(StandardCharsets.UTF_8)));

        assertThatThrownBy(() -> precheck.requireValid(archive, metadata("assets/logo.png")))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting("errorCode").isEqualTo("PLUGIN_VALIDATION_ICON_INVALID");
    }

    @Test
    @DisplayName("SVG 里带 script：拒绝")
    void svgWithScriptIsRejected() {
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>"
                .getBytes(StandardCharsets.UTF_8);
        List<PackageEntry> archive = List.of(entry("logo.svg", svg));

        assertThatThrownBy(() -> precheck.requireValid(archive, metadata("logo.svg")))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting("errorCode").isEqualTo("PLUGIN_VALIDATION_ICON_INVALID");
    }

    private static PackageEntry entry(String path, byte[] bytes) {
        return new PackageEntry(path, bytes, bytes.length, PackageEntries.contentTypeOf(path));
    }
}
