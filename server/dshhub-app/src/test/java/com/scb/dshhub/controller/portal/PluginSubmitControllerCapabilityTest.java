package com.scb.dshhub.controller.portal;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginSubmitCapabilitiesResponse;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.plugin.PluginSubmitService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockMultipartHttpServletRequest;
import org.springframework.context.support.StaticMessageSource;

/**
 * T04：{@code GET /api/v1/plugins/submit-capabilities} 的控制器纪律。
 *
 * <p>控制器只做两件事：确认身份、把结果塞进统一信封。判定规则不在这一层，
 * 错误体也不在这一层（硬规则 1）。
 */
class PluginSubmitControllerCapabilityTest {

    private final PluginSubmitService submissionService = mock(PluginSubmitService.class);
    private final PluginSubmitController controller = new PluginSubmitController(
            submissionService, mock(com.scb.dshhub.service.plugin.PluginVersionProgressService.class), responseFactory());

    @Test
    @DisplayName("anonymous caller gets a structured 401, never a capability payload")
    void anonymousIsRejected() {
        LocalizedDomainException error = catchThrowableOfType(
                () -> controller.submitCapabilities(null, Map.of()), LocalizedDomainException.class);

        assertThat(error).isNotNull();
        assertThat(error.errorCode()).isEqualTo("PLUGIN_AUTH_UNAUTHENTICATED");
        assertThat(error.statusCode()).isEqualTo(401);
        verifyNoInteractions(submissionService);
    }

    @Test
    @DisplayName("an authenticated caller's capability payload is forwarded verbatim")
    void forwardsTheServiceResult() {
        PluginSubmitCapabilitiesResponse payload = new PluginSubmitCapabilitiesResponse(true, null,
                List.of(new PluginSubmitCapabilitiesResponse.NamespaceCapability("team-alpha",
                        "TEAM", true, null)));
        Map<Long, NamespaceRole> roles = Map.of(7L, NamespaceRole.OWNER);
        when(submissionService.resolveCapability(roles)).thenReturn(payload);

        PlatformPrincipal principal = new PlatformPrincipal("user-1", "user-1", "user-1@example.com",
                null, "github", Set.of("USER"));
        ApiResponse<PluginSubmitCapabilitiesResponse> response = controller.submitCapabilities(principal,
                roles);

        assertThat(response.code()).isZero();
        assertThat(response.data()).isSameAs(payload);
        verify(submissionService).resolveCapability(roles);
    }

    @ParameterizedTest
    @ValueSource(strings = {"category", "labels"})
    void rejectsLabelFieldsBeforeAcceptingSubmission(String field) {
        PlatformPrincipal principal = new PlatformPrincipal("user-1", "user-1", "user-1@example.com",
                null, "github", Set.of("USER"));
        for (String source : List.of("npm", "git")) {
            DomainBadRequestException error = catchThrowableOfType(() -> controller.submitJson(
                    Map.of("sourceType", source, "namespace", "team", "visibility", "PUBLIC", field, "editor-pick"),
                    principal, Map.of(), new MockHttpServletRequest()), DomainBadRequestException.class);
            assertThat(error).isNotNull();
            assertThat(error.statusCode()).isEqualTo(400);
        }

        MockMultipartFile zip = new MockMultipartFile("package", "package.zip", "application/zip", new byte[] {1});
        MockMultipartHttpServletRequest formRequest = new MockMultipartHttpServletRequest();
        formRequest.addParameter(field, "editor-pick");
        MockMultipartHttpServletRequest partRequest = new MockMultipartHttpServletRequest();
        partRequest.addFile(new MockMultipartFile(field, "labels.txt", "text/plain", new byte[] {1}));
        for (MockMultipartHttpServletRequest request : List.of(formRequest, partRequest)) {
            DomainBadRequestException error = catchThrowableOfType(() -> controller.submitMultipart(
                    "team", "PUBLIC", "zip", zip, principal, Map.of(), request), DomainBadRequestException.class);
            assertThat(error).isNotNull();
            assertThat(error.statusCode()).isEqualTo(400);
        }
        verifyNoInteractions(submissionService);
    }

    private ApiResponseFactory responseFactory() {
        StaticMessageSource messageSource = new StaticMessageSource();
        messageSource.addMessage("response.success.read", java.util.Locale.getDefault(), "ok");
        return new ApiResponseFactory(messageSource,
                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC),
                new RequestIdAccessor());
    }
}
