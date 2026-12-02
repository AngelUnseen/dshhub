package com.iflytek.dshhub.service.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.namespace.NamespaceStatus;
import com.iflytek.dshhub.domain.namespace.NamespaceType;
import com.iflytek.dshhub.domain.plugin.ArchiveLimits;
import com.iflytek.dshhub.domain.plugin.GitErrors;
import com.iflytek.dshhub.domain.plugin.GitSourceConfig;
import com.iflytek.dshhub.domain.plugin.NpmRegistryPort;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginPackageInspector;
import com.iflytek.dshhub.domain.plugin.PluginRepository;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionFieldContract;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRepository;
import com.iflytek.dshhub.domain.plugin.PluginSubmitCapabilityConfig;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.iflytek.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.storage.ObjectStorageService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 回归保护 8：绕过 UI 直连 API 夹带任何不支持字段必须 400（design §16 第 8 条）。 */
class PluginGitSubmissionFieldTest {

    private PluginSubmissionService service;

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
        service = new PluginSubmissionService(
                mock(PluginSubmissionRepository.class), mock(PluginRepository.class),
                mock(PluginVersionRepository.class), namespaces, mock(NpmRegistryPort.class),
                new SafeZipExtractor(), new NpmTarballNormalizer(), new PluginPackageInspector(),
                mock(ObjectStorageService.class), mock(AuditLogService.class),
                mock(RequestIdAccessor.class), limits,
                new PluginSubmitCapabilityConfig(true, false), GitSourceConfig.disabled(),
                Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void everyForbiddenFieldIsRejectedBeforeAnyNetworkOrPersistence() {
        for (String field : PluginSubmissionFieldContract.GIT_FORBIDDEN_PAYLOAD_FIELDS) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("namespace", "personal");
            body.put("visibility", PluginVisibility.PUBLIC.name());
            body.put("sourceType", "git");
            body.put("url", "git@git.corp:team/dsh-plugin.git");
            body.put(field, "attack");
            PluginSubmissionCommand command = PluginSubmissionCommand.json(
                    "personal", "PUBLIC", "git", body);
            PluginApiException error = assertThrows(PluginApiException.class,
                    () -> service.accept(command, "user-1",
                            Map.of(1L, NamespaceRole.OWNER), null));
            assertEquals(PluginSubmissionFieldContract.GIT_FIELD_ERROR_CODE, error.errorCode());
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
        PluginApiException error = assertThrows(PluginApiException.class,
                () -> service.accept(PluginSubmissionCommand.json("personal", "PUBLIC", "git", body),
                        "user-1", Map.of(1L, NamespaceRole.OWNER), null));
        assertEquals(GitErrors.HOST_NOT_ALLOWED, error.errorCode());
    }
}
