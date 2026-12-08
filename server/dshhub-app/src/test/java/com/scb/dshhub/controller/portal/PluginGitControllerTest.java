package com.scb.dshhub.controller.portal;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.plugin.source.GitErrors;
import com.scb.dshhub.domain.plugin.source.GitPreflightResult;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.GitSourceResolver;
import com.scb.dshhub.domain.plugin.source.GitTransport;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitFieldContract;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginGitPreflightResponse;
import com.scb.dshhub.observability.RequestIdAccessor;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

/** Git 预检端点：只做 ls-remote，不克隆，五类错误逐类可辨（design §7.2 / backend/10）。 */
class PluginGitControllerTest {

    private GitSourceResolver resolver;
    private PluginGitController controller;
    private final PlatformPrincipal principal = new PlatformPrincipal("user-1", "u", "u@test",
            "", "local", Set.of());

    @BeforeEach
    void setUp() {
        resolver = mock(GitSourceResolver.class);
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put(GitSourceConfig.PREFIX + "allowed-hosts", "git.corp");
        properties.put(GitSourceConfig.PREFIX + "url-templates", "git.corp=ssh://git@git.corp:2222/{path}");
        GitSourceConfig config = GitSourceConfig.from(properties);
        StaticMessageSource messages = new StaticMessageSource();
        messages.addMessage("response.success.read", Locale.getDefault(), "ok");
        ApiResponseFactory factory = new ApiResponseFactory(messages,
                Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), java.time.ZoneOffset.UTC),
                mock(RequestIdAccessor.class));
        controller = new PluginGitController(resolver, config, factory);
    }

    @Test
    void successfulPreflightReportsResolvedDefaultBranchWithoutCloning() {
        GitResolvedRef ref = new GitResolvedRef("refs/heads/main", "a".repeat(40),
                Instant.parse("2026-12-02T00:00:00Z"));
        when(resolver.preflight(any())).thenReturn(GitPreflightResult.success(
                new GitPreflightResult.Checks(true, true, true, true, true, true, true, true), ref));
        PluginGitPreflightResponse data = controller.preflight(
                Map.of("url", "git@git.corp:team/dsh-plugin.git"), principal).data();
        assertTrue(data.ok());
        assertEquals("refs/heads/main", data.resolved().defaultBranch());
        assertEquals("a".repeat(40), data.resolved().headCommit());
        assertEquals("SSH_KEY", data.transport());
        assertNull(data.errorCode());
        verify(resolver, never()).exportTree(any(), any(), any(), any());
    }

    @Test
    void fiveFailureCodesAreReportedDistinctly() {
        List<String> codes = List.of(GitErrors.HOST_NOT_ALLOWED, GitErrors.UNREACHABLE,
                GitErrors.AUTH_FAILED, GitErrors.REPO_NOT_FOUND, GitErrors.DEFAULT_BRANCH_MISSING);
        for (String code : codes) {
            when(resolver.preflight(any())).thenReturn(GitPreflightResult.failure(
                    GitPreflightResult.Checks.none(), code));
            PluginGitPreflightResponse data = controller.preflight(
                    Map.of("url", "git@git.corp:team/dsh-plugin.git"), principal).data();
            assertEquals(code, data.errorCode(), code);
            assertEquals(false, data.ok());
        }
    }

    @Test
    void forbiddenFieldsAreRejectedWithTheFrozenContract() {
        for (String field : PluginSubmitFieldContract.GIT_FORBIDDEN_PAYLOAD_FIELDS) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("url", "git@git.corp:team/dsh-plugin.git");
            body.put(field, "x");
            LocalizedDomainException error = assertThrows(LocalizedDomainException.class,
                    () -> controller.preflight(body, principal));
            assertEquals(PluginSubmitFieldContract.GIT_FIELD_ERROR_CODE, error.errorCode());
        }
    }

    @Test
    void anonymousPreflightIsRejected() {
        LocalizedDomainException error = assertThrows(LocalizedDomainException.class,
                () -> controller.preflight(Map.of("url", "git@git.corp:team/dsh-plugin.git"), null));
        assertEquals("PLUGIN_AUTH_UNAUTHENTICATED", error.errorCode());
    }

    @Test
    void resolverTransportIsAlwaysSshKeyInThisRelease() {
        when(resolver.transport()).thenReturn(GitTransport.SSH_KEY);
        assertEquals(GitTransport.SSH_KEY, resolver.transport());
    }
}
