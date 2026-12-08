package com.scb.dshhub.controller.portal;

import com.scb.dshhub.domain.shared.exception.DomainConflictException;


import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginPublishRetryRequest;
import com.scb.dshhub.dto.PluginVersionReview;
import com.scb.dshhub.observability.RequestIdAccessor;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

/**
 * 重试发布端点的控制器纪律（design §7.2 / §7.4.1，tasks.md T13）。
 *
 * <p>控制器只做三件事：取可信身份、校验动作取值、转发。权限/前置/幂等/审计都在
 * {@code PluginPublishRetryService}（那里已有矩阵测试）；这里钉住 HTTP 面的两条硬规则：
 * 未登录 401、非 RETRY 动作 400，以及响应体不携带任何发布状态字段（S20 的精神）。
 */
class PluginPublishControllerTest {

    private final com.scb.dshhub.service.plugin.PluginPublishRetryService retryService =
            mock(com.scb.dshhub.service.plugin.PluginPublishRetryService.class);
    private final PluginPublishController controller =
            new PluginPublishController(retryService, responseFactory());

    private final PlatformPrincipal principal = new PlatformPrincipal("author", "author",
            "author@example.com", null, "github", Set.of("USER"));

    @Test
    @DisplayName("RETRY 请求被原样转发：身份、角色、平台角色与追踪上下文齐备")
    void forwardsTheRetryCommand() {
        var request = new PluginPublishRetryRequest("RETRY");
        var platformAdmin = new PlatformPrincipal("admin", "admin", "admin@example.com",
                null, "github", Set.of("USER", "SKILL_ADMIN"));

        ApiResponse<Void> response = controller.retryPublish("team", "demo", "1.0.0", request,
                platformAdmin, Map.of(), null);

        assertThat(response.code()).isZero();
        verify(retryService).retryPublish(eq("team"), eq("demo"), eq("1.0.0"), eq("admin"),
                eq(Map.of()), eq(Set.of("USER", "SKILL_ADMIN")), any());
    }

    @Test
    @DisplayName("未登录：401 PLUGIN_AUTH_UNAUTHENTICATED，不触达服务层")
    void rejectsAnonymousCallers() {
        var failure = assertThrows(LocalizedDomainException.class,
                () -> controller.retryPublish("team", "demo", "1.0.0",
                        new PluginPublishRetryRequest("RETRY"), null, Map.of(), null));

        assertThat(failure.statusCode()).isEqualTo(401);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_AUTH_UNAUTHENTICATED");
        verifyNoInteractions(retryService);
    }

    @Test
    @DisplayName("非 RETRY 动作（含缺省请求体）一律 400")
    void rejectsNonRetryActions() {
        assertThrows(DomainBadRequestException.class,
                () -> controller.retryPublish("team", "demo", "1.0.0",
                        new PluginPublishRetryRequest("PUBLISH"), principal, Map.of(), null));
        assertThrows(DomainBadRequestException.class,
                () -> controller.retryPublish("team", "demo", "1.0.0", null, principal, Map.of(), null));
        verifyNoInteractions(retryService);
    }

    @Test
    @DisplayName("服务层抛出的结构化错误原样穿透（409 npm/git 不可重试），控制器不手写错误体")
    void propagatesStructuredErrors() {
        doThrow(new DomainConflictException("plugin.error.publishNotRetryable", "PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE", Map.of())).when(retryService)
                .retryPublish(any(), any(), any(), any(), any(), any(), any());

        var failure = assertThrows(LocalizedDomainException.class,
                () -> controller.retryPublish("team", "demo", "1.0.0",
                        new PluginPublishRetryRequest("RETRY"), principal, Map.of(), null));

        assertThat(failure.statusCode()).isEqualTo(409);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE");
    }

    @Test
    @DisplayName("S20 黑名单：审核面 DTO 与响应记录不得携带 publishState/published/publishAttempt/publishError/nextAttemptAt")
    void reviewFaceRecordsCarryNoPublishStateFields() {
        Set<String> banned = Set.of("publishState", "published", "publishAttempt", "publishError",
                "nextAttemptAt");
        for (var record : new Class<?>[]{PluginVersionReview.class,
                com.scb.dshhub.dto.PluginPublishRetryRequest.class}) {
            for (var component : record.getRecordComponents()) {
                assertThat(banned).doesNotContain(component.getName());
            }
        }
        // 版本实体允许承载这些字段（内部状态），但审核面的投影必须干净——上面两条 record 已覆盖。
        assertThat(PluginVersion.class.getSimpleName()).isEqualTo("PluginVersion");
    }

    private ApiResponseFactory responseFactory() {
        StaticMessageSource messageSource = new StaticMessageSource();
        messageSource.addMessage("response.success.updated", Locale.getDefault(), "ok");
        return new ApiResponseFactory(messageSource,
                Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC),
                new RequestIdAccessor());
    }
}
