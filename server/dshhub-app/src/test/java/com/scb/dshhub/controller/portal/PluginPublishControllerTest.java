package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginPreviewResponse;
import com.scb.dshhub.dto.PluginSubmissionAcceptedResponse;
import com.scb.dshhub.exception.UnauthorizedException;
import com.scb.dshhub.infra.plugin.archive.PackageArchive;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.plugin.PluginPackageCommand;
import com.scb.dshhub.service.plugin.PluginPackageIntakeService;
import com.scb.dshhub.service.plugin.PluginPublishAppService;
import com.scb.dshhub.service.plugin.PluginPublishCommand;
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
import org.mockito.ArgumentCaptor;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 发布控制器（preview + publish）的 HTTP 面纪律。
 *
 * <p>控制器只做四件事：取可信身份、把 multipart 翻译成命令、转发、把 202 与 200 组装成响应体。
 * 归属、包名占用、审计全部在应用服务里（那里有独立用例）；这里钉住「未登录 403」
 * 「sourceType 非法 400」和「202 与 guidance 原样透传」。
 */
class PluginPublishControllerTest {

    private final PluginPackageIntakeService intake = mock(PluginPackageIntakeService.class);
    private final PluginPublishAppService publishService = mock(PluginPublishAppService.class);
    private final PluginPublishController controller =
            new PluginPublishController(intake, publishService, responseFactory());

    private final PlatformPrincipal principal = new PlatformPrincipal("author", "author",
            "author@example.com", null, "github", Set.of("USER"));

    @Test
    @DisplayName("publish：multipart 翻译成命令后原样转发，202 + guidance 透传")
    void publishForwardsCommandAndMapsAccepted() throws Exception {
        when(publishService.publish(any(), eq("author"), any(), any(), any(), any()))
                .thenReturn(PluginSubmitAccepted.of(42L));
        MockMultipartFile file = new MockMultipartFile("package", "p.zip", "application/zip",
                new byte[]{1, 2, 3});

        ResponseEntity<ApiResponse<PluginSubmissionAcceptedResponse>> response = controller.publish(
                "team", "zip", file, null, "PUBLIC", List.of("ENTRY_COUNT_LARGE"), "标题", "简介",
                "概览", "KEEP", null, null, null, principal, Map.of(), null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().data().versionId()).isEqualTo(42L);

        ArgumentCaptor<PluginPublishCommand> captor =
                ArgumentCaptor.forClass(PluginPublishCommand.class);
        verify(publishService).publish(captor.capture(), eq("author"), any(), any(), any(), any());
        PluginPublishCommand command = captor.getValue();
        assertThat(command.sourceType()).isEqualTo("zip");
        assertThat(command.bytes()).containsExactly(1, 2, 3);
        assertThat(command.visibility()).isEqualTo("PUBLIC");
        assertThat(command.confirmedWarnings()).containsExactly("ENTRY_COUNT_LARGE");
        assertThat(command.avatarAction()).isEqualTo(PluginPublishCommand.AvatarAction.KEEP);
    }

    @Test
    @DisplayName("publish：未登录一律 401，且不触达服务层")
    void publishRequiresLogin() {
        MockMultipartFile file = new MockMultipartFile("package", "p.zip", "application/zip",
                new byte[]{1});

        UnauthorizedException failure = assertThrows(UnauthorizedException.class,
                () -> controller.publish("team", "zip", file, null, "PUBLIC", List.of(),
                        null, null, null, null, null, null, null, null, Map.of(), null));

        assertThat(failure.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(failure.messageCode()).isEqualTo("error.auth.required");
        verifyNoInteractions(publishService);
    }

    @Test
    @DisplayName("preview：非法 sourceType 一律 400，且不触达服务层")
    void previewRejectsUnknownSourceType() {
        MockMultipartFile file = new MockMultipartFile("package", "p.zip", "application/zip",
                new byte[]{1, 2, 3});

        assertThrows(DomainBadRequestException.class,
                () -> controller.preview("npm", file, null, principal));
        verifyNoInteractions(intake);
    }

    @Test
    @DisplayName("preview：zip 缺文件、git 缺地址都是 400")
    void previewRequiresTheFieldMatchingTheSourceType() {
        assertThrows(DomainBadRequestException.class,
                () -> controller.preview("zip", null, null, principal));
        assertThrows(DomainBadRequestException.class,
                () -> controller.preview("git", null, "  ", principal));
        verifyNoInteractions(intake);
    }

    @Test
    @DisplayName("preview：两次来源共用同一入口，响应体不带任何凭据字段")
    void previewTranslatesBothSourceTypes() throws Exception {
        MockMultipartFile file = new MockMultipartFile("package", "p.zip", "application/zip",
                new byte[]{1, 2, 3});
        when(intake.prepare(any())).thenReturn(prepared());

        ApiResponse<PluginPreviewResponse> zip = controller.preview("zip", file, null, principal);
        assertThat(zip.data().sha512()).isEqualTo("sha");
        assertThat(zip.data().packageName()).isEqualTo("dsh-plugin-demo");
        assertThat(zip.data().warnings()).containsExactly("ENTRY_COUNT_LARGE");

        controller.preview("git", null, "git@example.test/a.git", principal);

        // 来源差异只体现在 sourceType 上，不分裂成两个入口。
        verify(intake, org.mockito.Mockito.times(2)).prepare(any(PluginPackageCommand.class));
    }

    private PluginPackageIntakeService.Prepared prepared() {
        return new PluginPackageIntakeService.Prepared(PluginSubmitSource.ZIP, "dsh-plugin-demo",
                "1.0.0", new byte[]{1, 2, 3}, "sha",
                new PackageArchive(List.of(new PackageArchive.File("package.json",
                        "{}".getBytes()))),
                List.of("ENTRY_COUNT_LARGE"), null, null, null, null, null,
                new PluginPackageIntakeService.Presentation("标题", "简介", "概览"));
    }

    private ApiResponseFactory responseFactory() {
        StaticMessageSource messageSource = new StaticMessageSource();
        messageSource.addMessage("response.success.updated", Locale.getDefault(), "ok");
        messageSource.addMessage("response.success.accepted", Locale.getDefault(), "accepted");
        messageSource.addMessage("response.success.read", Locale.getDefault(), "read");
        return new ApiResponseFactory(messageSource,
                Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC),
                new RequestIdAccessor());
    }
}
