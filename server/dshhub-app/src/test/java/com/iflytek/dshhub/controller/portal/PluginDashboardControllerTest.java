package com.iflytek.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginDashboardPage;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.repository.PluginPageQueryRepository;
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
 * 这里钉住"默认值"与"匿名不炸"两条——默认值写错会让侧栏第一页只显示 10 条，
 * 而匿名分支写错会 500（该端点本该被安全链挡在 401）。
 */
class PluginDashboardControllerTest {

    private final PluginPageQueryRepository pageQueryRepository = mock(PluginPageQueryRepository.class);
    private final PluginDashboardController controller =
            new PluginDashboardController(pageQueryRepository, responseFactory());

    private final PlatformPrincipal principal = new PlatformPrincipal("user-1", "user-1",
            "user-1@example.com", null, "github", Set.of("USER"));

    @Test
    @DisplayName("缺省分页：page=0、size=20，且只查当前用户")
    void usesDocumentedPagingDefaults() {
        PluginDashboardPage page = PluginDashboardPage.empty();
        when(pageQueryRepository.loadOwnPage(eq("user-1"), isNull(), eq(0),
                eq(PluginPageQueryRepository.DEFAULT_DASHBOARD_PAGE_SIZE))).thenReturn(page);

        ApiResponse<PluginDashboardPage> response =
                controller.myPlugins(principal, null, null, null);

        assertThat(response.code()).isZero();
        assertThat(response.data()).isSameAs(page);
        verify(pageQueryRepository).loadOwnPage("user-1", null, 0,
                PluginPageQueryRepository.DEFAULT_DASHBOARD_PAGE_SIZE);
        assertThat(PluginPageQueryRepository.DEFAULT_DASHBOARD_PAGE_SIZE).isEqualTo(20);
    }

    @Test
    @DisplayName("显式分页与关键词原样透传")
    void forwardsExplicitPagingAndKeyword() {
        controller.myPlugins(principal, "hello", 2, 24);

        verify(pageQueryRepository).loadOwnPage("user-1", "hello", 2, 24);
    }

    @Test
    @DisplayName("没有调用方投影时不查库、不抛异常（安全链保证 401，这里只防 500）")
    void toleratesMissingPrincipal() {
        when(pageQueryRepository.loadOwnPage(isNull(), isNull(), eq(0), eq(20)))
                .thenReturn(PluginDashboardPage.empty());

        ApiResponse<PluginDashboardPage> response =
                controller.myPlugins(null, null, null, null);

        assertThat(response.data().items()).isEmpty();
        verify(pageQueryRepository).loadOwnPage(null, null, 0, 20);
    }

    private ApiResponseFactory responseFactory() {
        StaticMessageSource messageSource = new StaticMessageSource();
        messageSource.addMessage("response.success.read", Locale.getDefault(), "ok");
        return new ApiResponseFactory(messageSource,
                Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC),
                new RequestIdAccessor());
    }
}
