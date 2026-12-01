package com.iflytek.dshhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;

/**
 * 插件市场的结构化错误体（design §7.3 {@code PluginError}，§7.4.1 落地硬规则 1）。
 *
 * <p><b>裸对象，不套 {@code ApiResponse}</b>：三段各司其职——
 * <ul>
 *   <li>{@code error} = i18n key（文案可改、四语言各一份）；</li>
 *   <li>{@code errorCode} = 稳定契约（发布后改名即破坏兼容）；</li>
 *   <li>{@code details} = 机器可读上下文（前端据 {@code details.guidance} 决定渲染哪个动作）。</li>
 * </ul>
 *
 * <p>本记录是插件错误<b>唯一</b>的渲染产物：控制器与 service 一律抛
 * {@code PluginApiException}，由 {@code GlobalExceptionHandler} 组装这里，
 * 禁止 {@code ResponseEntity.status(409).body(Map.of("error", ...))} 这类手写点。
 *
 * <p>红线：不得出现堆栈、内部路径、registry 地址、token；{@code message} 只是服务端兜底文案，
 * 仅供展示与日志，<b>禁止作为分支依据</b>（§16 S22）。
 */
@Schema(name = "PluginError",
        description = "本地化领域异常统一体（不含堆栈与凭据）。前端只许按 errorCode 分支（§7.2.2）："
                + "error = i18n key（文案可改、四语言各一份）；errorCode = 稳定契约（发布后改名即破坏兼容）；"
                + "details = 机器可读上下文（前端据 details.guidance 决定渲染哪个自修动作）")
public record PluginErrorResponse(
        @Schema(description = "i18n key，按 locale 渲染",
                example = "plugin.error.visibilityInvalid",
                requiredMode = Schema.RequiredMode.REQUIRED)
        String error,

        @Schema(description = "稳定错误码，见 §7.4.1 全集；发布后不得改名，且不得由 error 反推",
                example = "PLUGIN_VALIDATION_VISIBILITY_INVALID",
                requiredMode = Schema.RequiredMode.REQUIRED)
        String errorCode,

        @Schema(description = "服务端渲染的兜底文案，仅供展示与日志；禁止作为分支依据（§16 S22）。"
                + "文案语言随请求 locale 变化，任何代码都不得据此判断错误类型",
                nullable = true,
                requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String message,

        @Schema(description = "按族定义的结构化上下文（§7.4.1）：guidance 为可自修动作枚举，"
                + "前端据此决定渲染哪个按钮而不是读文案；缺省为空对象而不是 null",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @JsonInclude(JsonInclude.Include.ALWAYS)
        Map<String, Object> details
) {

    public PluginErrorResponse {
        details = details == null ? Map.of() : Map.copyOf(details);
    }
}
