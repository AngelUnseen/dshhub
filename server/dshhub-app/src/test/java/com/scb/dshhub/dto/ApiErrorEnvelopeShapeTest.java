package com.scb.dshhub.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 统一错误信封的形状契约（收敛后的 §7.3 / §7.4.1）。
 *
 * <p>三件事必须同时成立：
 * <ol>
 *   <li>带稳定码的错误在<b>同一个</b> {@code ApiResponse} 信封里暴露 {@code errorCode} 与
 *       {@code details}，不再有裸 {@code PluginError} 响应体；</li>
 *   <li>不带码的错误（技能侧绝大多数异常）保持历史五字段形状，不因插件侧收敛而被加字段；</li>
 *   <li>{@code errorCode}/{@code details}/{@code errorArgs} 都是 {@code NON_NULL}：
 *       为空时整个字段消失，而不是出现 {@code null}。</li>
 * </ol>
 */
class ApiErrorEnvelopeShapeTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    @DisplayName("coded error exposes errorCode and details inside the envelope")
    void codedErrorCarriesCodeAndDetails() throws Exception {
        ApiResponse<Void> body = new ApiResponse<>(409, "该版本已存在", null, Instant.EPOCH, "rid-1",
                "PLUGIN_CONFLICT_VERSION_EXISTS", null,
                Map.of("version", "1.0.0", "sourceType", "git"));

        String json = mapper.writeValueAsString(body);

        assertThat(json)
                .contains("\"errorCode\":\"PLUGIN_CONFLICT_VERSION_EXISTS\"")
                .contains("\"sourceType\":\"git\"")
                .contains("\"version\":\"1.0.0\"")
                // 裸错误体字段已下线：前端只能按 errorCode 分支
                .doesNotContain("\"error\":")
                .doesNotContain("\"message\":");
    }

    @Test
    @DisplayName("uncoded error keeps the five-field envelope shape")
    void uncodedErrorKeepsLegacyShape() throws Exception {
        ApiResponse<Void> body = new ApiResponse<>(400, "参数不合法", null, Instant.EPOCH, "rid-2");

        String json = mapper.writeValueAsString(body);

        assertThat(json)
                .contains("\"code\":400")
                .contains("\"msg\":\"参数不合法\"")
                .doesNotContain("errorCode")
                .doesNotContain("details")
                .doesNotContain("errorArgs");
    }

    @Test
    @DisplayName("empty details are omitted rather than serialized as null")
    void emptyDetailsAreOmitted() throws Exception {
        ApiResponse<Void> body = new ApiResponse<>(401, null, null, Instant.EPOCH, "rid-3",
                "PLUGIN_AUTH_UNAUTHENTICATED", null, null);

        String json = mapper.writeValueAsString(body);

        assertThat(json).contains("\"errorCode\":\"PLUGIN_AUTH_UNAUTHENTICATED\"");
        assertThat(json).doesNotContain("\"details\"");
        assertThat(json).doesNotContain("\"errorArgs\"");
    }

    @Test
    @DisplayName("token errors still carry their argument list")
    void tokenErrorsKeepErrorArgs() throws Exception {
        ApiResponse<Void> body = new ApiResponse<>(403, "Token 缺少能力", null, Instant.EPOCH, "rid-4",
                "error.apiToken.capabilityDenied", List.of("skill:publish"), null);

        String json = mapper.writeValueAsString(body);

        assertThat(json).contains("\"errorArgs\":[\"skill:publish\"]");
    }
}
