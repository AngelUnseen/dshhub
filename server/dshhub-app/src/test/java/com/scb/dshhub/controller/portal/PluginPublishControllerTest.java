package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginPreviewResponse;
import com.scb.dshhub.dto.PluginPublishRequest;
import com.scb.dshhub.dto.PluginSubmitCapabilitiesResponse;
import com.scb.dshhub.dto.PluginSubmissionAcceptedResponse;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.plugin.PluginPreviewCommand;
import com.scb.dshhub.service.plugin.PluginPreviewService;
import com.scb.dshhub.service.plugin.PluginPublishAccessGuard;
import com.scb.dshhub.service.plugin.PluginPublishAppService;
import com.scb.dshhub.service.plugin.PluginSubmitAccepted;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 发布控制器（preview + publish）的 HTTP 面纪律（决策定稿 §二）。
 *
 * <p>控制器只做四件事：取可信身份、把载荷翻译成命令、转发、把 202 与 200 组装成响应体。
 * 归属、幂等、包名占用、审计全部在 {@code PluginPublishAppService}（那里有独立用例）；
 * 这里钉住「未登录 401」「sourceType 非法 400」和「202 与 guidance 原样透传」。
 */
class PluginPublishControllerTest {

    private final PluginPreviewService previewService = mock(PluginPreviewService.class);
    private final PluginPublishAppService publishService = mock(PluginPublishAppService.class);
    private final PluginPublishAccessGuard accessGuard = mock(PluginPublishAccessGuard.class);
    private final PluginPublishController controller =
            new PluginPublishController(previewService, publishService, accessGuard,
                    responseFactory());

    private final PlatformPrincipal principal = new PlatformPrincipal("author", "author",
            "author@example.com", null, "github", Set.of("USER"));

    @Test
    @DisplayName("publish：身份、路径空间、可见范围与确认项原样转发，202 + guidance 透传")
    void publishForwardsCommandAndMapsAccepted() {
        when(publishService.publish(any(), eq("author"), any(), any()))
                .thenReturn(PluginSubmitAccepted.of(42L));

        ResponseEntity<ApiResponse<PluginSubmissionAcceptedResponse>> response =
                controller.publish("team",
                        new PluginPublishRequest("plugin/preview/u/package.tgz", "PUBLIC", List.of()),
                        principal, Map.of(), null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).isNotNull();
        PluginSubmissionAcceptedResponse payload = response.getBody().data();
        assertThat(payload.versionId()).isEqualTo(42L);
        assertThat(payload.status()).isEqualTo("DRAFT");
        // 新建路径没有 guidance：那是「重放一个上架失败的版本」才有的字段。
        assertThat(payload.guidance()).isNull();
    }

    @Test
    @DisplayName("publish：幂等重放带上 RETRY guidance，状态取版本行当前值而不是 DRAFT")
    void publishPropagatesReplayGuidance() {
        when(publishService.publish(any(), any(), any(), any()))
                .thenReturn(PluginSubmitAccepted.replay(7L,
                        com.scb.dshhub.domain.plugin.PluginVersionStatus.PUBLISH_FAILED));

        ResponseEntity<ApiResponse<PluginSubmissionAcceptedResponse>> response =
                controller.publish("team",
                        new PluginPublishRequest("plugin/preview/u/package.tgz", "PRIVATE", List.of()),
                        principal, Map.of(), null);

        PluginSubmissionAcceptedResponse payload = response.getBody().data();
        assertThat(payload.versionId()).isEqualTo(7L);
        assertThat(payload.status()).isEqualTo("PUBLISH_FAILED");
        assertThat(payload.guidance()).isEqualTo("RETRY");
    }

    @Test
    @DisplayName("未登录：401 PLUGIN_AUTH_UNAUTHENTICATED，不触达服务层")
    void rejectsAnonymousCallers() {
        var failure = assertThrows(LocalizedDomainException.class,
                () -> controller.publish("team",
                        new PluginPublishRequest("plugin/preview/u/package.tgz", "PUBLIC", List.of()),
                        null, Map.of(), null));

        assertThat(failure.statusCode()).isEqualTo(401);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_AUTH_UNAUTHENTICATED");
        verifyNoInteractions(publishService);
    }

    @Test
    @DisplayName("preview：非法 sourceType 一律 400，且不触达服务层")
    void previewRejectsUnknownSourceType() {
        MockMultipartFile file = new MockMultipartFile("package", "p.zip", "application/zip",
                new byte[]{1, 2, 3});

        assertThrows(DomainBadRequestException.class,
                () -> controller.preview("team", "npm", file, null, principal, Map.of()));
        verifyNoInteractions(previewService);
    }

    @Test
    @DisplayName("preview：zip 缺文件、git 缺地址都是 400")
    void previewRequiresTheFieldMatchingTheSourceType() {
        assertThrows(DomainBadRequestException.class,
                () -> controller.preview("team", "zip", null, null, principal, Map.of()));
        assertThrows(DomainBadRequestException.class,
                () -> controller.preview("team", "git", null, "  ", principal, Map.of()));
        verifyNoInteractions(previewService);
    }

    @Test
    @DisplayName("preview：zip 走 package 字段，git 走 gitUrl 字段")
    void previewTranslatesBothSourceTypes() throws Exception {
        MockMultipartFile file = new MockMultipartFile("package", "p.zip", "application/zip",
                new byte[]{1, 2, 3});
        when(previewService.preview(any(), eq("author"), any()))
                .thenReturn(new PluginPreviewResponse("plugin/preview/u/package.tgz", "sha", "p",
                        "1.0.0", "zip", 1, 3L, List.of(), true, Map.of(), null, null));

        ApiResponse<PluginPreviewResponse> zip = controller.preview("team", "zip", file, null,
                principal, Map.of());
        assertThat(zip.data().fileId()).isEqualTo("plugin/preview/u/package.tgz");

        controller.preview("team", "git", null, "git@example.test/a.git", principal, Map.of());

        // 两次都必须是同一份命令类型：来源差异只体现在 sourceType 上，不分裂成两个入口。
        verify(previewService, times(2)).preview(any(PluginPreviewCommand.class), eq("author"),
                any());
    }

    @Test
    @DisplayName("revoke：fileId 与当前用户原样转发")
    void revokeForwardsFileIdAndActor() {
        ApiResponse<Void> response = controller.revokePreview("plugin/preview/u/package.tgz",
                principal);

        assertThat(response.code()).isZero();
        verify(previewService).revoke(eq("plugin/preview/u/package.tgz"), eq("author"));
    }

    @Test
    @DisplayName("能力表：转发当前用户的角色映射")
    void capabilitiesForwardRoles() {
        when(accessGuard.resolveCapability(any()))
                .thenReturn(new PluginSubmitCapabilitiesResponse(false, "spaceNotEnabled", List.of()));

        ApiResponse<PluginSubmitCapabilitiesResponse> response =
                controller.publishCapabilities(principal, Map.of());

        assertThat(response.data().available()).isFalse();
        verify(accessGuard).resolveCapability(Map.of());
    }

    private ApiResponseFactory responseFactory() {
        StaticMessageSource messageSource = new StaticMessageSource();
        messageSource.addMessage("response.success.updated", Locale.getDefault(), "ok");
        messageSource.addMessage("response.success.accepted", Locale.getDefault(), "accepted");
        messageSource.addMessage("response.success.read", Locale.getDefault(), "read");
        messageSource.addMessage("response.success.deleted", Locale.getDefault(), "deleted");
        return new ApiResponseFactory(messageSource,
                Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC),
                new RequestIdAccessor());
    }
}
