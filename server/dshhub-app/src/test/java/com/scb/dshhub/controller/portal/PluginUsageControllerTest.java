package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.MessageResponse;
import com.scb.dshhub.exception.GlobalExceptionHandler;
import com.scb.dshhub.metrics.DSHHubMetrics;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.security.SensitiveLogSanitizer;
import com.scb.dshhub.service.plugin.PluginUsageAppService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 复制提示词上报端点：匿名可调用（与技能侧下载同口径），防刷只靠限流注解。
 */
class PluginUsageControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");

    private final PluginUsageAppService service = mock(PluginUsageAppService.class);
    private final RequestIdAccessor requestId = mock(RequestIdAccessor.class);
    private final ApiResponseFactory responseFactory = new ApiResponseFactory(
            new StaticMessageSource(), Clock.fixed(NOW, ZoneOffset.UTC), requestId);

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new PluginUsageController(service, responseFactory))
                .setControllerAdvice(new GlobalExceptionHandler(responseFactory,
                        mock(SensitiveLogSanitizer.class), mock(DSHHubMetrics.class), requestId))
                .build();
    }

    @Test
    void anonymousCallerWithoutUserIdAttributeIsCounted() throws Exception {
        // 匿名请求没有 userId 属性。把 @RequestAttribute 写回必填，这里会立刻变成 400——
        // 那正是"匿名也计数"这条口径最容易被无声改坏的地方。
        when(service.recordPromptCopy(eq("team"), eq("demo"), isNull(), anyMap()))
                .thenReturn(new MessageResponse("Prompt copy recorded"));

        mvc().perform(post("/api/web/plugins/team/demo/prompt-copies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.msg").value("response.success.created"));

        verify(service).recordPromptCopy(eq("team"), eq("demo"), isNull(), org.mockito.ArgumentMatchers.eq(Map.of()));
    }

    @Test
    void invisiblePluginIsForbiddenForAnonymousCallers() throws Exception {
        // 匿名不等于"谁都能计数"：看不见的插件，复制这件事本身不成立。
        when(service.recordPromptCopy(eq("team"), eq("demo"), isNull(), anyMap()))
                .thenThrow(new DomainForbiddenException("error.plugin.access.denied", "demo"));

        mvc().perform(post("/api/web/plugins/team/demo/prompt-copies"))
                .andExpect(status().isForbidden());
    }

    @Test
    void theAnonymousEndpointKeepsItsRateLimit() throws Exception {
        // 拆掉登录墙的前提是限流：这条注解现在是唯一的防刷闸，别在清"过时的登录要求"时顺手删掉。
        RateLimit limit = PluginUsageController.class
                .getMethod("recordPromptCopy", String.class, String.class, String.class, Map.class)
                .getAnnotation(RateLimit.class);

        assertThat(limit).isNotNull();
        assertThat(limit.category()).isEqualTo("prompt-copy");
        assertThat(limit.authenticated()).isEqualTo(120);
        assertThat(limit.anonymous()).isEqualTo(30);
    }
}
