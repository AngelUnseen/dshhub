package com.iflytek.dshhub.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.dshhub.observability.RequestIdAccessor;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

/**
 * T04 / S22：技能发布的「版本已存在」必须带**稳定消息码**，其余错误的信封形状保持不变。
 *
 * <p>背景：技能发布页要按码判断「版本已存在」，而 {@code msg} 是按 locale 渲染后的文案。
 * 靠文案匹配（被移除的反面案例）会在翻译/改词时失效，因此该码额外回填 {@code errorCode}。
 *
 * <p>为什么不做"全量回填"：错误信封的字段集合是**已文档化的契约**——
 * {@code docs/03-authentication-design.md}「拒绝原因」写的是「保留数字 {@code code}、本地化
 * {@code msg} 和 {@code requestId}，<b>Token 错误另返回</b>稳定 {@code errorCode} 与
 * {@code errorArgs}」；{@code docs/06-api-design.md} 同口径；CLI 侧还有「恰好 5 个字段」的断言。
 * 因此只有 apiToken 家族与白名单里的码会多出字段。
 */
class ApiResponseFactoryStableCodeTest {

    private static final String VERSION_EXISTS = "error.skill.version.exists";
    private static final String NO_PERMISSION = "error.skill.noPermission";
    private static final String API_TOKEN_SCOPE_MISSING = "error.apiToken.scope.missing";

    private ApiResponseFactory factory() {
        StaticMessageSource messageSource = new StaticMessageSource();
        messageSource.addMessage(VERSION_EXISTS, Locale.getDefault(), "版本已存在：1.0.0");
        messageSource.addMessage(NO_PERMISSION, Locale.getDefault(), "无权限");
        messageSource.addMessage(API_TOKEN_SCOPE_MISSING, Locale.getDefault(), "令牌缺少权限：{0}");
        return new ApiResponseFactory(messageSource,
                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC),
                new RequestIdAccessor());
    }

    @Test
    @DisplayName("the version-conflict code is exposed as a stable errorCode, copy stays localized")
    void versionExistsCarriesStableCode() {
        ApiResponse<Void> response = factory().error(400, VERSION_EXISTS, "1.0.0");

        assertThat(response.errorCode()).isEqualTo(VERSION_EXISTS);
        assertThat(response.msg()).isEqualTo("版本已存在：1.0.0");
        assertThat(response.code()).isEqualTo(400);
        // 只加码、不加出参：字段集合的增量最小化。
        assertThat(response.errorArgs()).isNull();
    }

    @Test
    @DisplayName("other errors keep the frozen 5-field envelope (no errorCode, no errorArgs)")
    void otherErrorsKeepTheEnvelope() {
        ApiResponse<Void> response = factory().error(403, NO_PERMISSION);

        assertThat(response.errorCode()).isNull();
        assertThat(response.errorArgs()).isNull();
        assertThat(response.msg()).isEqualTo("无权限");
    }

    @Test
    @DisplayName("the apiToken family keeps messageCode plus positional args (documented behaviour)")
    void apiTokenFamilyKeepsItsArgs() {
        ApiResponse<Void> response = factory().error(403, API_TOKEN_SCOPE_MISSING, "skills:read");

        assertThat(response.errorCode()).isEqualTo(API_TOKEN_SCOPE_MISSING);
        assertThat(response.errorArgs()).containsExactly("skills:read");
        assertThat(response.msg()).isEqualTo("令牌缺少权限：skills:read");
    }
}
