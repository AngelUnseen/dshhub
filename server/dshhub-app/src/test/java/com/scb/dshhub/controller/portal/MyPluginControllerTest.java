package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.exception.UnauthorizedException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.plugin.MyPluginAppService;
import java.util.List;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

/**
 * 「我的插件」控制器纪律（{@code design §7.3}，{@code §16} S26 ④）。
 *
 * <p>控制器只做三件事：取调用方 id、给分页参数补默认值、塞进统一信封。
 * 分页与认证方式对齐我的技能接口。
 */
class MyPluginControllerTest {

    private final MyPluginAppService myPluginAppService = mock(MyPluginAppService.class);
    private final MyPluginController controller =
            new MyPluginController(myPluginAppService, responseFactory());

    private final PlatformPrincipal principal = new PlatformPrincipal("user-1", "user-1",
            "user-1@example.com", null, "github", Set.of("USER"));

    @Test
    @DisplayName("缺省分页：page=0、size=10，且只查当前用户")
    void usesDocumentedPagingDefaults() {
        PageResponse<PluginSummaryResponse> page = new PageResponse<>(List.of(), 0, 0, 10);
        when(myPluginAppService.listMyPlugins("user-1", 0, 10, null, null, null)).thenReturn(page);

        ApiResponse<PageResponse<PluginSummaryResponse>> response =
                controller.listMyPlugins(0, 10, null, null, null, principal);

        assertThat(response.code()).isZero();
        assertThat(response.data()).isSameAs(page);
        verify(myPluginAppService).listMyPlugins("user-1", 0, 10, null, null, null);
    }

    @Test
    @DisplayName("显式分页、状态、关键词和命名空间原样透传")
    void forwardsExplicitPagingAndKeyword() {
        controller.listMyPlugins(2, 24, PluginStatus.LISTED, "hello", "space", principal);

        verify(myPluginAppService).listMyPlugins("user-1", 2, 24, PluginStatus.LISTED, "hello", "space");
    }

    @Test
    @DisplayName("没有调用方时拒绝访问")
    void rejectsMissingPrincipal() {
        assertThatThrownBy(() -> controller.listMyPlugins(0, 10, null, null, null, null))
                .isInstanceOf(UnauthorizedException.class);
        verifyNoInteractions(myPluginAppService);
    }

    private ApiResponseFactory responseFactory() {
        StaticMessageSource messageSource = new StaticMessageSource();
        messageSource.addMessage("response.success.read", Locale.getDefault(), "ok");
        return new ApiResponseFactory(messageSource,
                Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC),
                new RequestIdAccessor());
    }
}
