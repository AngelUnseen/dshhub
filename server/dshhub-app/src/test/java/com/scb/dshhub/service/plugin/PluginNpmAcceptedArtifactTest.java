package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceMemberService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PluginNpmAcceptedArtifactTest {
    private static final Instant NOW = Instant.parse("2026-12-06T00:00:00Z");
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final NpmRegistryPort registry = mock(NpmRegistryPort.class);
    private final PluginNpmPreflight preflight = mock(PluginNpmPreflight.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final java.util.concurrent.atomic.AtomicReference<PluginVersion> acceptedVersion =
            new java.util.concurrent.atomic.AtomicReference<>();

    private PluginSubmitService service() {
        var namespaces = mock(NamespaceRepository.class);
        var namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(1L);
        when(namespace.getType()).thenReturn(NamespaceType.GLOBAL);
        when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("personal")).thenReturn(Optional.of(namespace));
        when(plugins.save(any(Plugin.class))).thenAnswer(call -> {
            Plugin saved = call.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 7L);
            return saved;
        });
        when(versions.save(any(PluginVersion.class))).thenAnswer(call -> {
            PluginVersion saved = call.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 8L);
            acceptedVersion.set(saved);
            return saved;
        });
        when(versions.findById(8L)).thenAnswer(call -> Optional.ofNullable(acceptedVersion.get()));
        return new PluginSubmitService(plugins, versions, namespaces,
                mock(NamespaceMemberService.class),
                registry, new SafeZipExtractor(), new NpmTarballNormalizer(), new PluginMetadataParser(),
                storage, mock(AuditLogService.class), mock(RequestIdAccessor.class),
                new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                        512L * 1024L, 10, 8L * 1024L * 1024L),
                new PluginSubmitCapabilityConfig(true, false), GitSourceConfig.disabled(),
                null, preflight, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private PluginSubmitCommand command() {
        return PluginSubmitCommand.json("personal", "PUBLIC", "npm",
                Map.of("sourceType", "npm", "packageName", "demo"));
    }

    @Test
    void acceptedRequestStagesThePreflightBytesWithoutResolvingLatestAgain() {
        byte[] bytes = {1, 2, 3};
        when(preflight.inspect("demo", NOW)).thenReturn(
                new PluginNpmPreflight.Result("demo", "1.0.0", NOW, bytes, "a".repeat(128)));
        var service = service();
        var prepared = service.prepare(command(), "author", Map.of(1L, NamespaceRole.OWNER));
        service.accept(prepared, "author", Map.of(1L, NamespaceRole.OWNER), null);
        var version = org.mockito.ArgumentCaptor.forClass(PluginVersion.class);
        verify(versions, org.mockito.Mockito.atLeastOnce()).save(version.capture());
        assertThat(version.getValue().getStatus()).isEqualTo(PluginVersionStatus.DRAFT);
        assertThat(version.getValue().getStagedTarballKey()).isEqualTo("plugin/staging/8/package.tgz");
        assertThat(PluginSubmitPayload.resolvedVersion(version.getValue().getSourcePayload()))
                .contains("1.0.0");
        verify(storage).putObject(eq("plugin/staging/8/package.tgz"), any(), eq(3L),
                eq("application/gzip"));
        verify(registry, never()).resolveLatest(anyString());
        verify(registry, never()).downloadTarball(anyString(), anyString(), any());
    }

    @Test
    void artifactPreflightFailureLeavesNoRecord() {
        when(preflight.inspect("demo", NOW)).thenThrow(new IllegalStateException("download failed"));
        assertThatThrownBy(() -> service().prepare(command(), "author", Map.of(1L, NamespaceRole.OWNER)))
                .isInstanceOf(IllegalStateException.class);
        verify(storage, never()).putObject(anyString(), any(), any(Long.class), anyString());
    }
}
