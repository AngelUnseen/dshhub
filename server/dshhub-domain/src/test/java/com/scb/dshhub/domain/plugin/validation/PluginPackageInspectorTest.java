package com.scb.dshhub.domain.plugin.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.metadata.PluginIconValidation;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * 图标与 README 快照校验（design §4.2 图标校验表，PRD §11 验收 10）。
 *
 * <p>图标按<b>魔数</b>判类型，不按扩展名；SVG 另外禁止脚本、事件属性与外部引用。
 * 清单（{@code package.json}）的解析与结构校验见
 * {@code com.scb.dshhub.domain.plugin.metadata.PluginMetadataParserTest}。
 */
class PluginPackageInspectorTest {

    private final PluginPackageInspector inspector = new PluginPackageInspector();

    @Test
    void bundlePatchIsAcceptedWhenPresent() {
        assertThatCode(() -> inspector.requireBundlePatch(true)).doesNotThrowAnyException();
    }

    @Test
    void missingBundlePatchIsRejectedWithAFrozenCode() {
        assertThatThrownBy(() -> inspector.requireBundlePatch(false))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("plugin.error.bundlePatchMissing");
        assertThat(PluginMarketContract.SYNCHRONOUS_ERROR_CODES)
                .contains(PluginPackageInspector.BUNDLE_PATCH_MISSING);
        assertThat(PluginPackageInspector.BUNDLE_PATCH_FILE).isEqualTo("cordis.patch.yml");
    }

    @Test
    void pngIconIsDetectedByMagicNumber() {
        byte[] png = concat(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a},
                new byte[16]);

        PluginIconValidation validation = inspector.validateIcon(png);

        assertThat(validation.valid()).isTrue();
        assertThat(validation.extension()).isEqualTo("png");
        assertThat(validation.contentType()).isEqualTo("image/png");
    }

    @Test
    void renamedExtensionCannotSmuggleExecutableContent() {
        byte[] script = "#!/bin/sh\necho hi\n".getBytes(StandardCharsets.UTF_8);

        PluginIconValidation validation = inspector.validateIcon(script);

        assertThat(validation.valid()).isFalse();
        assertThat(validation.reasonCode()).isEqualTo("PLUGIN_VALIDATION_ICON_INVALID");
        assertThat(PluginMarketContract.SYNCHRONOUS_ERROR_CODES).contains(validation.reasonCode());
    }

    @Test
    void oversizedIconIsRejected() {
        byte[] png = new byte[PluginPackageInspector.MAX_ICON_BYTES + 1];
        png[0] = (byte) 0x89;
        png[1] = 'P';
        png[2] = 'N';
        png[3] = 'G';
        png[4] = 0x0d;
        png[5] = 0x0a;
        png[6] = 0x1a;
        png[7] = 0x0a;

        PluginIconValidation validation = inspector.validateIcon(png);

        assertThat(validation.valid()).isFalse();
        assertThat(validation.reason()).contains("32 KiB");
    }

    @Test
    void svgWithScriptOrEventHandlerOrExternalReferenceIsRejected() {
        assertThat(inspector.validateIcon(svg("<svg><script>alert(1)</script></svg>")).valid()).isFalse();
        assertThat(inspector.validateIcon(svg("<svg onload=\"alert(1)\"></svg>")).valid()).isFalse();
        assertThat(inspector.validateIcon(
                svg("<svg><image xlink:href=\"https://evil.example/x.png\"/></svg>")).valid()).isFalse();
    }

    @Test
    void cleanSvgIsAccepted() {
        PluginIconValidation validation =
                inspector.validateIcon(svg("<svg width=\"16\" height=\"16\"><rect/></svg>"));

        assertThat(validation.valid()).isTrue();
        assertThat(validation.extension()).isEqualTo("svg");
        assertThat(validation.contentType()).isEqualTo("image/svg+xml");
    }

    @Test
    void missingIconByteArrayIsInvalidButAbsentDeclarationIsFine() {
        assertThat(inspector.validateIcon(null).valid()).isFalse();
        assertThat(PluginIconValidation.absent().valid()).isTrue();
    }

    @Test
    void readmeSnapshotIsBounded() {
        String huge = "a".repeat(PluginPackageInspector.MAX_README_CHARS + 10);

        assertThat(inspector.snapshotReadme(huge)).hasSize(PluginPackageInspector.MAX_README_CHARS);
        assertThat(inspector.snapshotReadme(" ")).isNull();
    }

    private byte[] svg(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private byte[] concat(byte[] head, byte[] tail) {
        byte[] result = Arrays.copyOf(head, head.length + tail.length);
        System.arraycopy(tail, 0, result, head.length, tail.length);
        return result;
    }
}
