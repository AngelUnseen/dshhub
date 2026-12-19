package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.security.ScannerType;
import com.scb.dshhub.domain.security.SecurityAudit;
import com.scb.dshhub.domain.security.SecurityAuditRepository;
import com.scb.dshhub.domain.security.SecuritySubjectType;
import com.scb.dshhub.domain.security.SecurityVerdict;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.service.SecurityScanRetryAppService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 插件审计面与技能侧同形：只有列表，且"不可见"与"不存在"收敛成同一个 404。
 */
class PluginSecurityAuditControllerTest {

    private static final long PLUGIN_ID = 7L;
    private static final long VERSION_ID = 11L;
    private static final long NAMESPACE_ID = 3L;

    private final SecurityAuditRepository audits = mock(SecurityAuditRepository.class);
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final SecurityScanRetryAppService retry = mock(SecurityScanRetryAppService.class);

    private PluginSecurityAuditController controller;

    @BeforeEach
    void setUp() {
        controller = new PluginSecurityAuditController(audits, namespaces, plugins, versions, retry,
                new ApiResponseFactory(new StaticMessageSource(), java.time.Clock.systemUTC(),
                        mock(com.scb.dshhub.observability.RequestIdAccessor.class)),
                new ObjectMapper());

        Namespace namespace = new Namespace("team", "Team", "owner");
        ReflectionTestUtils.setField(namespace, "id", NAMESPACE_ID);
        when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
        Plugin plugin = mock(Plugin.class);
        when(plugin.getId()).thenReturn(PLUGIN_ID);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(plugins.findByNamespaceIdAndSlug(NAMESPACE_ID, "demo")).thenReturn(Optional.of(plugin));
        when(plugins.findById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        PluginVersion version = mock(PluginVersion.class);
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getCreatedBy()).thenReturn("author");
        when(versions.findByPluginIdAndVersion(PLUGIN_ID, "1.0.0")).thenReturn(Optional.of(version));
    }

    @Test
    @DisplayName("a namespace member reads the latest audit per scanner")
    void memberReadsAudits() {
        SecurityAudit audit = mock(SecurityAudit.class);
        when(audit.getId()).thenReturn(5L);
        when(audit.getScannerType()).thenReturn(ScannerType.PLUGIN_SCANNER);
        when(audit.getVerdict()).thenReturn(SecurityVerdict.SUSPICIOUS);
        when(audit.getFindings()).thenReturn("[]");
        when(audits.findLatestActiveByVersionIdAndSubjectType(VERSION_ID, SecuritySubjectType.PLUGIN_VERSION))
                .thenReturn(List.of(audit));

        var response = controller.getSecurityAudits("team", "demo", "1.0.0",
                Map.of(NAMESPACE_ID, NamespaceRole.MEMBER), principal("member-1"));

        assertThat(response.data()).hasSize(1);
        assertThat(response.data().getFirst().verdict()).isEqualTo(SecurityVerdict.SUSPICIOUS);
        assertThat(response.data().getFirst().scannerType()).isEqualTo("plugin-scanner");
    }

    @Test
    @DisplayName("an outsider gets 404 rather than a distinguishable 403")
    void outsiderSeesNotFound() {
        assertThatThrownBy(() -> controller.getSecurityAudits("team", "demo", "1.0.0",
                Map.of(), principal("outsider")))
                .isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    @DisplayName("an anonymous caller never reaches the repository")
    void anonymousIsRejected() {
        assertThatThrownBy(() -> controller.getSecurityAudits("team", "demo", "1.0.0", Map.of(), null))
                .isInstanceOf(DomainNotFoundException.class);
        org.mockito.Mockito.verifyNoInteractions(audits);
    }

    @Test
    @DisplayName("retry delegates to the shared retry service with the resolved coordinates")
    void retryDelegates() {
        when(retry.retryPlugin(eq("team"), eq("demo"), eq("1.0.0"), eq("author"), any(), any(), any()))
                .thenReturn(new com.scb.dshhub.dto.LifecycleMutationResponse(PLUGIN_ID, VERSION_ID,
                        "RETRY_SECURITY_SCAN", "SCANNING"));

        var response = controller.retrySecurityScan("team", "demo", "1.0.0",
                principal("author"), Map.of(NAMESPACE_ID, NamespaceRole.OWNER),
                new org.springframework.mock.web.MockHttpServletRequest());

        assertThat(response.data().status()).isEqualTo("SCANNING");
    }

    private static PlatformPrincipal principal(String userId) {
        return new PlatformPrincipal(userId, userId, userId + "@example.com", null, "session", Set.of());
    }
}
