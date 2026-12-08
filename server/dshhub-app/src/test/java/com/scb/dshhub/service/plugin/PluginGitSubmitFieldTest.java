package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.source.GitErrors;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitFieldContract;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 回归保护 8：绕过 UI 直连 API 夹带任何不支持字段必须 400（design §16 第 8 条）。 */
class PluginGitSubmitFieldTest {

    private PluginSubmitService service;

    @BeforeEach
    void setUp() {
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(1L);
        when(namespace.getSlug()).thenReturn("personal");
        when(namespace.getType()).thenReturn(NamespaceType.GLOBAL);
        when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("personal")).thenReturn(Optional.of(namespace));
        ArchiveLimits limits = new ArchiveLimits(2000, 200L * 1024L * 1024L, 8L * 1024L * 1024L,
                512L * 1024L, 10, 8L * 1024L * 1024L);
        service = new PluginSubmitService(
                mock(PluginRepository.class), mock(PluginVersionRepository.class), namespaces,
                mock(com.scb.dshhub.domain.namespace.NamespaceMemberService.class), mock(NpmRegistryPort.class),
                new SafeZipExtractor(), new NpmTarballNormalizer(), new PluginMetadataParser(),
                mock(ObjectStorageService.class), mock(AuditLogService.class),
                mock(RequestIdAccessor.class), limits,
                new PluginSubmitCapabilityConfig(true, false), GitSourceConfig.disabled(),
                mock(PluginGitPreflight.class), mock(PluginNpmPreflight.class),
                Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void everyForbiddenFieldIsRejectedBeforeAnyNetworkOrPersistence() {
        for (String field : PluginSubmitFieldContract.GIT_FORBIDDEN_PAYLOAD_FIELDS) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("namespace", "personal");
            body.put("visibility", PluginVisibility.PUBLIC.name());
            body.put("sourceType", "git");
            body.put("url", "git@git.corp:team/dsh-plugin.git");
            body.put(field, "attack");
            PluginSubmitCommand command = PluginSubmitCommand.json(
                    "personal", "PUBLIC", "git", body);
            LocalizedDomainException error = assertThrows(LocalizedDomainException.class,
                    () -> service.accept(command, "user-1",
                            Map.of(1L, NamespaceRole.OWNER), null));
            assertEquals(PluginSubmitFieldContract.GIT_FIELD_ERROR_CODE, error.errorCode());
            assertEquals(400, error.statusCode());
        }
    }

    @Test
    void cleanGitPayloadFailsClosedWhenHostWhitelistIsEmpty() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("namespace", "personal");
        body.put("visibility", PluginVisibility.PUBLIC.name());
        body.put("sourceType", "git");
        body.put("url", "git@git.corp:team/dsh-plugin.git");
        LocalizedDomainException error = assertThrows(LocalizedDomainException.class,
                () -> service.accept(PluginSubmitCommand.json("personal", "PUBLIC", "git", body),
                        "user-1", Map.of(1L, NamespaceRole.OWNER), null));
        assertEquals(GitErrors.HOST_NOT_ALLOWED, error.errorCode());
    }
}
