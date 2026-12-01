package com.iflytek.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.label.LabelDefinition;
import com.iflytek.dshhub.domain.label.LabelDefinitionRepository;
import com.iflytek.dshhub.domain.label.LabelType;
import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginLabel;
import com.iflytek.dshhub.domain.plugin.PluginLabelRepository;
import com.iflytek.dshhub.domain.plugin.PluginLabelService;
import com.iflytek.dshhub.domain.plugin.PluginRepository;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.exception.GlobalExceptionHandler;
import com.iflytek.dshhub.metrics.DSHHubMetrics;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.security.SensitiveLogSanitizer;
import com.iflytek.dshhub.service.plugin.PluginIndexService;
import com.iflytek.dshhub.service.plugin.PluginLabelAppService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PluginLabelControllerTest {
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest(name = "{0} {1} {2} returns {3}")
    @MethodSource("permissions")
    void labelMutationsAuthorizeAndRecordOnlySuccessfulChanges(
            Actor actor, LabelType type, HttpMethod method, int expectedStatus) throws Exception {
        var namespaces = mock(NamespaceRepository.class);
        var plugins = mock(PluginRepository.class);
        var links = mock(PluginLabelRepository.class);
        var definitions = mock(LabelDefinitionRepository.class);
        var index = mock(PluginIndexService.class);
        var audit = mock(AuditLogService.class);
        var requestId = mock(RequestIdAccessor.class);
        when(requestId.current()).thenReturn("trace-123");
        var namespace = new Namespace("team", "Team", "author");
        ReflectionTestUtils.setField(namespace, "id", 1L);
        when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
        var plugin = new Plugin(1L, "demo", "dsh-demo", "author", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 2L);
        plugin.markListed(42L);
        when(plugins.findLockedListedByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(plugin));
        var definition = new LabelDefinition("pick", type, true, 1, "super");
        ReflectionTestUtils.setField(definition, "id", 3L);
        when(definitions.findBySlug("pick")).thenReturn(Optional.of(definition));
        boolean attach = HttpMethod.PUT.equals(method);
        if (!attach) {
            when(links.findByPluginId(2L)).thenReturn(List.of(new PluginLabel(2L, 3L, "author")));
        }

        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var responseFactory = new ApiResponseFactory(new StaticMessageSource(), clock, requestId);
        var app = new PluginLabelAppService(namespaces, plugins, new PluginLabelService(links, definitions),
                index, audit, requestId, clock);
        var mvc = MockMvcBuilders.standaloneSetup(new PluginLabelController(app))
                .setControllerAdvice(new GlobalExceptionHandler(responseFactory,
                        mock(SensitiveLogSanitizer.class), mock(DSHHubMetrics.class), requestId))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();

        var principal = new PlatformPrincipal(actor.id(), actor.id(), null, null, "test",
                actor.superAdmin() ? Set.of("SUPER_ADMIN") : Set.of());
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        var roles = actor.role() == null ? Map.<Long, NamespaceRole>of() : Map.of(1L, actor.role());

        mvc.perform(request(method, "/api/v1/plugins/team/demo/labels/pick")
                        .requestAttr("userNsRoles", roles).header("User-Agent", "S27"))
                .andExpect(status().is(expectedStatus));

        if (expectedStatus == 204) {
            assertThat(plugin.getUpdatedAt()).isEqualTo(NOW);
            verify(index).markDirty();
            verify(audit).record(eq(actor.id()), eq(attach ? "PLUGIN_LABEL_ATTACH" : "PLUGIN_LABEL_DETACH"),
                    eq("PLUGIN"), eq(2L), eq("trace-123"), any(), eq("S27"), contains("pick"));
            if (attach) {
                verify(links).save(any(PluginLabel.class));
            } else {
                verify(links).delete(2L, 3L);
            }
        } else {
            assertThat(plugin.getUpdatedAt()).isNull();
            verifyNoInteractions(links, index, audit);
        }
    }

    static Stream<Arguments> permissions() {
        return Stream.of(new Actor("author", null, false, true),
                        new Actor("admin", NamespaceRole.ADMIN, false, true),
                        new Actor("super", null, true, true),
                        new Actor("member", NamespaceRole.MEMBER, false, false),
                        new Actor("outsider", null, false, false))
                .flatMap(actor -> Stream.of(LabelType.RECOMMENDED, LabelType.PRIVILEGED)
                        .flatMap(type -> Stream.of(HttpMethod.PUT, HttpMethod.DELETE)
                                .map(method -> Arguments.of(actor, type, method,
                                        actor.manager() && (actor.superAdmin() || type == LabelType.RECOMMENDED)
                                                ? 204 : 403))));
    }

    record Actor(String id, NamespaceRole role, boolean superAdmin, boolean manager) {
    }
}
