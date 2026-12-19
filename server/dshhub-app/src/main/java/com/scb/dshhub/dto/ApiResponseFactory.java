package com.scb.dshhub.dto;

import com.scb.dshhub.observability.RequestIdAccessor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;
import org.springframework.context.i18n.LocaleContextHolder;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

@Component
public class ApiResponseFactory {

    /**
     * 需要额外回填稳定 {@code errorCode} 的消息码白名单。
     *
     * <p>为什么不是全量回填：错误信封的字段集合是**已文档化的契约**——
     * {@code docs/03-authentication-design.md}「拒绝原因」一节写的是
     * 「保留数字 {@code code}、本地化 {@code msg} 和 {@code requestId}，<b>Token 错误另返回</b>
     * 稳定 {@code errorCode} 与字符串数组 {@code errorArgs}」，{@code docs/06-api-design.md}
     * 同口径。CLI 侧也有「恰好 5 个字段」的断言。因此这里与 {@code error.apiToken.*} 特例同构：
     * 只有真正需要前端**按码分支**的错误才登记。
     *
     * <ul>
     *   <li>{@code error.skill.version.exists}：技能发布页据此渲染「版本已存在」的专用结果区；
     *       靠文案匹配会在翻译/改词时失效（design §16 S22 的反面案例）。</li>
     * </ul>
     *
     * <p>插件市场不走这条路径：它的 {@code errorCode} 由异常自身携带
     * （{@code LocalizedDomainException#errorCode()}），与消息码白名单无关。
     */
    private static final Set<String> STABLE_CODE_MESSAGE_CODES = Set.of("error.skill.version.exists");

    private final MessageSource messageSource;
    private final Clock clock;
    private final RequestIdAccessor requestIdAccessor;

    public ApiResponseFactory(MessageSource messageSource,
                              Clock clock,
                              RequestIdAccessor requestIdAccessor) {
        this.messageSource = messageSource;
        this.clock = clock;
        this.requestIdAccessor = requestIdAccessor;
    }

    public <T> ApiResponse<T> ok(String messageCode, T data, Object... args) {
        String msg = messageSource.getMessage(messageCode, args, messageCode, LocaleContextHolder.getLocale());
        return new ApiResponse<>(0, msg, data, Instant.now(clock), requestIdAccessor.current());
    }

    public ApiResponse<Void> error(int code, String messageCode, Object... args) {
        String msg = messageSource.getMessage(messageCode, args, messageCode, LocaleContextHolder.getLocale());
        // apiToken 家族：既有行为（码 + 出参），docs/03-authentication-design.md 明文要求。
        if (messageCode.startsWith("error.apiToken.")) {
            var arguments = java.util.Arrays.stream(args).map(String::valueOf).toList();
            return new ApiResponse<>(code, msg, null, Instant.now(clock), requestIdAccessor.current(),
                    messageCode, arguments);
        }
        // 少数错误需要前端按稳定码分支（而不是按本地化文案），见常量注释。
        // 这里不加 errorArgs：信封的其余字段集合保持不变。
        if (STABLE_CODE_MESSAGE_CODES.contains(messageCode)) {
            return new ApiResponse<>(code, msg, null, Instant.now(clock), requestIdAccessor.current(),
                    messageCode, null);
        }
        return new ApiResponse<>(code, msg, null, Instant.now(clock), requestIdAccessor.current());
    }

    /**
     * 带稳定码与机器可读明细的错误信封。
     *
     * <p>插件市场的错误全部走这个重载：{@code errorCode} 来自
     * {@code LocalizedDomainException#errorCode()}，{@code details} 来自
     * {@code LocalizedDomainException#details()}。{@code errorCode} 为空时退化为普通信封
     * （技能侧不带码的异常保持原有五字段形状）。
     */
    public ApiResponse<Void> error(int code, String messageCode, String errorCode,
                                   Map<String, Object> details, Object... args) {
        if (errorCode == null || errorCode.isBlank()) {
            return error(code, messageCode, args);
        }
        // 解析不到翻译时 msg 保持 null：宁可让前端按 errorCode 兜底，也绝不把内部消息键
        // （plugin.error.xxx 之类）回显给用户。
        String msg = localizedOrNull(messageCode, args);
        return new ApiResponse<>(code, msg, null, Instant.now(clock), requestIdAccessor.current(),
                errorCode, null, details == null || details.isEmpty() ? null : details);
    }

    /**
     * 解析消息码对应的本地化文案；<b>解析不到时返回 {@code null}</b>（不回显消息码）。
     *
     * <p>缺翻译时宁可为 {@code null}，也不要把内部键名或任何内部细节回显给用户。
     */
    public String localizedOrNull(String messageCode, Object... args) {
        if (messageCode == null || messageCode.isBlank()) {
            return null;
        }
        String resolved = messageSource.getMessage(messageCode, args, (String) null,
                LocaleContextHolder.getLocale());
        return resolved == null || resolved.isBlank() ? null : resolved;
    }

    public ApiResponse<Void> errorMessage(int code, String msg) {
        return new ApiResponse<>(code, msg, null, Instant.now(clock), requestIdAccessor.current());
    }
}
