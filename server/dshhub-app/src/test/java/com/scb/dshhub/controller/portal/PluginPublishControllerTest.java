package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.support.PluginPackageArchiveExtractor;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginPackagePreviewResponse;
import com.scb.dshhub.dto.PluginSubmissionAcceptedResponse;
import com.scb.dshhub.exception.UnauthorizedException;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.plugin.PluginPackagePreviewService;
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
import org.springframework.web.multipart.MultipartFile;

/**
 * 发布控制器（package-preview + publish）的 HTTP 面纪律。
 *
 * <p>控制器只做四件事：取可信身份、把 multipart 翻译成「包内容」或命令、转发、组装响应体。
 * 归属、包名占用、审计全部在应用服务里（那里有独立用例）；这里钉住「未登录 403」
 * 「来源缺失 400」和「202 与 guidance 原样透传」。
 */
class PluginPublishControllerTest {

    private final PluginPackageArchiveExtractor extractor = mock(PluginPackageArchiveExtractor.class);
    private final PluginPackagePreviewService packagePreview = mock(PluginPackagePreviewService.class);
    private final PluginPublishAppService publishService = mock(PluginPublishAppService.class);
    private final PluginPublishController controller =
            new PluginPublishController(publishService, extractor, responseFactory(), packagePreview);

    private final PlatformPrincipal principal = new PlatformPrincipal("author", "author",
            "author@example.com", null, "github", Set.of("USER"));

    @Test
    @DisplayName("publish：multipart 翻译成命令后原样转发，202 + guidance 透传")
    void publishForwardsCommandAndMapsAccepted() throws Exception {
        when(publishService.publish(any(), eq("author"), any(), any(), any(), any()))
                .thenReturn(PluginSubmitAccepted.of(42L, PluginVersionStatus.PUBLISHING));
        MockMultipartFile file = new MockMultipartFile("package", "p.zip", "application/zip",
                new byte[] {1, 2, 3});

        ResponseEntity<ApiResponse<PluginSubmissionAcceptedResponse>> response = controller.publish(
                "team", "zip", file, null, "PUBLIC", List.of("ENTRY_COUNT_LARGE"), "标题", "简介",
                "概览", "KEEP", null, null, null, principal, Map.of(), null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().data().versionId()).isEqualTo(42L);
        // 状态原样透传：受理层回什么就写什么，控制器不加工（直发是 PUBLISHING，不是 DRAFT）。
        assertThat(response.getBody().data().status()).isEqualTo("PUBLISHING");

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
                new byte[] {1});

        UnauthorizedException failure = assertThrows(UnauthorizedException.class,
                () -> controller.publish("team", "zip", file, null, "PUBLIC", List.of(),
                        null, null, null, null, null, null, null, null, Map.of(), null));

        assertThat(failure.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(failure.messageCode()).isEqualTo("error.auth.required");
        verifyNoInteractions(publishService);
    }

    @Test
    @DisplayName("package-preview：未登录一律 401，且不解包")
    void previewRequiresLogin() {
        MockMultipartFile file = new MockMultipartFile("file", "p.zip", "application/zip",
                new byte[] {1, 2, 3});

        UnauthorizedException failure = assertThrows(UnauthorizedException.class,
                () -> controller.previewPackage(file, null, null));

        assertThat(failure.messageCode()).isEqualTo("error.auth.required");
        verifyNoInteractions(extractor, packagePreview);
    }

    @Test
    @DisplayName("package-preview：来源参数问题归一成 400，且不进入服务层")
    void previewNormalisesArgumentFailures() throws Exception {
        when(extractor.extract(nullable(MultipartFile.class), nullable(String.class)))
                .thenThrow(new IllegalArgumentException("A plugin package file or a git repository URL is required"));

        DomainBadRequestException failure = assertThrows(DomainBadRequestException.class,
                () -> controller.previewPackage(null, null, principal));

        assertThat(failure.messageCode()).isEqualTo("error.plugin.publish.package.invalid");
        assertThat(failure.messageArgs()).containsExactly(
                "A plugin package file or a git repository URL is required");
        verifyNoInteractions(packagePreview);
    }

    @Test
    @DisplayName("package-preview：ZIP 与 Git 共用同一个返回结构")
    void previewReturnsPackageDefaultsForBothSources() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "p.zip", "application/zip",
                new byte[] {1, 2, 3});
        List<PackageEntry> archive = List.of();
        when(extractor.extract(nullable(MultipartFile.class), nullable(String.class))).thenReturn(
                new PluginPackageArchiveExtractor.ExtractionResult(archive, null, null));
        when(packagePreview.preview(archive)).thenReturn(
                new PluginPackagePreviewResponse("@team/demo", "演示插件", "一句话简介", "一句话简介",
                        "包内概览", "1.0.0", false));

        ApiResponse<PluginPackagePreviewResponse> response = controller.previewPackage(file, null, principal);
        controller.previewPackage(null, "git@example.test/a.git", principal);

        assertThat(response.data().name()).isEqualTo("@team/demo");
        assertThat(response.data().displayName()).isEqualTo("演示插件");
        assertThat(response.data().version()).isEqualTo("1.0.0");
        verify(packagePreview, org.mockito.Mockito.times(2)).preview(archive);
    }

    @Test
    @DisplayName("package-preview：包内容不合规直接 400，不再返回检查报告")
    void invalidPackageFailsTheRequest() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "p.zip", "application/zip",
                new byte[] {1, 2, 3});
        List<PackageEntry> archive = List.of();
        when(extractor.extract(nullable(MultipartFile.class), nullable(String.class))).thenReturn(
                new PluginPackageArchiveExtractor.ExtractionResult(archive, null, null));
        when(packagePreview.preview(archive)).thenThrow(new DomainBadRequestException(
                "error.plugin.publish.package.invalid", "Missing bundle patch file: cordis.patch.yml"));

        DomainBadRequestException failure = assertThrows(DomainBadRequestException.class,
                () -> controller.previewPackage(file, null, principal));

        assertThat(failure.messageCode()).isEqualTo("error.plugin.publish.package.invalid");
        assertThat(failure.statusCode()).isEqualTo(400);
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
