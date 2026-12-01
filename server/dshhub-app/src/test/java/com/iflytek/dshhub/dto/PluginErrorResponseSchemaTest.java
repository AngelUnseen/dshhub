package com.iflytek.dshhub.dto;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Field;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * S22 ④：错误响应 schema 的 {@code message} 只是展示字段。
 *
 * <p>三个必须同时成立：
 * <ol>
 *   <li>{@code description} 写明「仅供展示与日志」，并明确禁止作为分支依据；</li>
 *   <li>{@code message} <b>不得</b>带 {@code enum}/{@code allowableValues}/{@code pattern}
 *       或任何契约语义——一旦带上，前端就会把文案当协议用；</li>
 *   <li>{@code errorCode} 给 {@code example} 但同样不给 {@code enum}（码集合可以增长）。</li>
 * </ol>
 *
 * <p>同时钉住 {@code error}/{@code errorCode} 是必填、{@code details} 缺省为空对象而不是 null。
 */
class PluginErrorResponseSchemaTest {

    @Test
    @DisplayName("message is display/log only and carries no contract semantics")
    void messageIsDisplayOnly() throws NoSuchFieldException {
        Schema schema = schemaOf("message");

        assertThat(schema.description())
                .contains("仅供展示与日志")
                .contains("禁止作为分支依据");
        assertThat(schema.nullable()).isTrue();
        assertThat(schema.allowableValues()).isEmpty();
        assertThat(schema.pattern()).isEmpty();
        assertThat(schema.example()).isEmpty();
        assertThat(schema.requiredMode()).isEqualTo(Schema.RequiredMode.NOT_REQUIRED);
    }

    @Test
    @DisplayName("errorCode is required with an example but without a frozen enum")
    void errorCodeHasExampleButNoEnum() throws NoSuchFieldException {
        Schema schema = schemaOf("errorCode");

        assertThat(schema.example()).isEqualTo("PLUGIN_VALIDATION_VISIBILITY_INVALID");
        assertThat(schema.allowableValues()).isEmpty();
        assertThat(schema.pattern()).isEmpty();
        assertThat(schema.requiredMode()).isEqualTo(Schema.RequiredMode.REQUIRED);
        assertThat(schema.description()).contains("不得由 error 反推");
    }

    @Test
    @DisplayName("error is the required i18n key")
    void errorIsRequired() throws NoSuchFieldException {
        Schema schema = schemaOf("error");
        assertThat(schema.requiredMode()).isEqualTo(Schema.RequiredMode.REQUIRED);
        assertThat(schema.example()).isEqualTo("plugin.error.visibilityInvalid");
    }

    @Test
    @DisplayName("details defaults to an empty object, never null")
    void detailsNeverNull() {
        PluginErrorResponse response = new PluginErrorResponse("plugin.error.unknown",
                "PLUGIN_VALIDATION_VISIBILITY_INVALID", null, null);

        assertThat(response.details()).isEmpty();
        assertThat(response.details()).isNotNull();
    }

    @Test
    @DisplayName("the schema description states the three-field split")
    void recordLevelDescriptionDocumentsTheSplit() {
        Schema schema = PluginErrorResponse.class.getAnnotation(Schema.class);
        assertThat(schema).isNotNull();
        assertThat(schema.name()).isEqualTo("PluginError");
        assertThat(schema.description())
                .contains("errorCode")
                .contains("guidance")
                .contains("不含堆栈与凭据");
    }

    private Schema schemaOf(String componentName) throws NoSuchFieldException {
        Field field = PluginErrorResponse.class.getDeclaredField(componentName);
        Schema schema = field.getAnnotation(Schema.class);
        assertThat(schema).as("record component %s must carry @Schema", componentName).isNotNull();
        return schema;
    }
}
