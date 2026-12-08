package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.doThrow;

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
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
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
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class PluginGitAcceptanceCoordinatesTest {
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginGitPreflight preflight = mock(PluginGitPreflight.class);
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private PluginVersion lastSavedVersion;

    private PluginSubmitService service() {
        var namespaces = mock(NamespaceRepository.class);
        var namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(1L);
        when(namespace.getSlug()).thenReturn("personal");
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
            lastSavedVersion = saved;
            return saved;
        });
        when(versions.findById(8L)).thenAnswer(call -> Optional.ofNullable(lastSavedVersion));
        var gitConfig = GitSourceConfig.from(Map.of(
                GitSourceConfig.PREFIX + "allowed-hosts", "git.corp",
                GitSourceConfig.PREFIX + "url-templates", "git.corp=ssh://git@git.corp:2222/{path}"));
        return new PluginSubmitService(plugins, versions, namespaces,
                mock(NamespaceMemberService.class), mock(NpmRegistryPort.class),
                new SafeZipExtractor(), new NpmTarballNormalizer(), new PluginMetadataParser(),
                storage, audit, mock(RequestIdAccessor.class),
                new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                        512L * 1024L, 10, 8L * 1024L * 1024L),
                new PluginSubmitCapabilityConfig(true, false), gitConfig, preflight,
                mock(PluginNpmPreflight.class), Clock.systemUTC());
    }

    private PluginSubmitCommand command() {
        return PluginSubmitCommand.json("personal", "PUBLIC", "git", Map.of(
                "sourceType", "git", "url", "git@git.corp:team/demo.git"));
    }

    @Test
    void realCoordinatesAndCommitAreFrozenBeforeInsert() {
        var ref = new GitResolvedRef("refs/heads/main", "a".repeat(40),
                Instant.parse("2026-12-06T00:00:00Z"));
        when(preflight.inspect(any())).thenReturn(new PluginGitPreflight.Result("@team/demo", "1.2.3", ref));
        var service = service();
        var prepared = service.prepare(command(), "author", Map.of(1L, NamespaceRole.OWNER));
        service.accept(prepared, "author", Map.of(1L, NamespaceRole.OWNER), null);
        verify(preflight, times(1)).inspect(any());
        // 包坐标与提交在受理事务里被冻结到版本行：不存在第二份提交记录。
        var acceptedVersion = ArgumentCaptor.forClass(PluginVersion.class);
        verify(versions).save(acceptedVersion.capture());
        assertThat(acceptedVersion.getValue().getVersion()).isEqualTo("1.2.3");
        assertThat(PluginSubmitPayload.gitCommit(acceptedVersion.getValue().getSourcePayload()))
                .contains(ref.commit());
        assertThat(acceptedVersion.getValue().getStatus()).isEqualTo(PluginVersionStatus.DRAFT);
    }

    @Test
    void acceptedGitArtifactIsStagedUnderTheVersionId() {
        var ref = new GitResolvedRef("refs/heads/main", "a".repeat(40),
                Instant.parse("2026-12-06T00:00:00Z"));
        byte[] tarball = new byte[] {1, 2, 3};
        String sha512 = java.util.HexFormat.of().formatHex(digest(tarball));
        when(preflight.inspect(any())).thenReturn(new PluginGitPreflight.Result(
                "@team/demo", "1.2.3", ref, tarball, sha512));

        var service = service();
        service.accept(service.prepare(command(), "author", Map.of(1L, NamespaceRole.OWNER)),
                "author", Map.of(1L, NamespaceRole.OWNER), null);

        verify(storage).putObject(eq("plugin/staging/8/package.tgz"), any(),
                eq(3L), eq("application/gzip"));
        var versionsSaved = ArgumentCaptor.forClass(PluginVersion.class);
        verify(versions, times(2)).save(versionsSaved.capture());
        assertThat(versionsSaved.getValue().getStagedTarballKey())
                .isEqualTo("plugin/staging/8/package.tgz");
        assertThat(versionsSaved.getValue().getSha512()).isEqualTo(sha512);
    }

    @Test
    void acceptanceAuditTargetsVersionWithTrustedRequestContext() {
        var ref = new GitResolvedRef("refs/heads/main", "a".repeat(40),
                Instant.parse("2026-12-06T00:00:00Z"));
        when(preflight.inspect(any())).thenReturn(new PluginGitPreflight.Result("@team/demo", "1.2.3", ref));
        var service = service();
        var prepared = service.prepare(command(), "author", Map.of(1L, NamespaceRole.OWNER));
        service.accept(prepared, "author", Map.of(1L, NamespaceRole.OWNER),
                new com.scb.dshhub.service.AuditRequestContext("127.0.0.1", "test-agent"));

        verify(audit).record(eq("author"), eq("PLUGIN_VERSION_ACCEPTED"), eq("PLUGIN_VERSION"),
                eq(8L), nullable(String.class), eq("127.0.0.1"), eq("test-agent"), any());
    }

    private static byte[] digest(byte[] value) {
        try {
            return java.security.MessageDigest.getInstance("SHA-512").digest(value);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void preflightFailureDoesNotCreateSubmissionOrVersion() {
        when(preflight.inspect(any())).thenThrow(new IllegalStateException("clone failed"));
        assertThatThrownBy(() -> service().prepare(command(), "author",
                Map.of(1L, NamespaceRole.OWNER))).isInstanceOf(IllegalStateException.class);
                verify(versions, never()).save(any());
    }

    @Test
    void derivedSlugCollisionIsRejectedBeforeAnyInsert() {
        var ref = new GitResolvedRef("refs/heads/main", "a".repeat(40), Instant.now());
        when(preflight.inspect(any())).thenReturn(new PluginGitPreflight.Result("@other/demo", "1.2.3", ref));
        when(plugins.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(Optional.of(mock(Plugin.class)));
        var service = service();

        assertThatThrownBy(() -> service.accept(service.prepare(command(), "author",
                Map.of(1L, NamespaceRole.OWNER)), "author", Map.of(1L, NamespaceRole.OWNER), null))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting(error -> ((LocalizedDomainException) error).errorCode())
                .isEqualTo("PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN");
        verify(versions, never()).save(any());
            }

    @Test
    void databaseUniqueRaceIsReportedAsVersionConflict() {
        var ref = new GitResolvedRef("refs/heads/main", "a".repeat(40), Instant.now());
        when(preflight.inspect(any())).thenReturn(new PluginGitPreflight.Result("@team/demo", "1.2.3", ref));
        var service = service();
        doThrow(new org.springframework.dao.DataIntegrityViolationException("unique race"))
                .when(versions).save(any(PluginVersion.class));

        assertThatThrownBy(() -> service.accept(service.prepare(command(), "author",
                Map.of(1L, NamespaceRole.OWNER)), "author", Map.of(1L, NamespaceRole.OWNER), null))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting(error -> ((LocalizedDomainException) error).errorCode())
                .isEqualTo("PLUGIN_CONFLICT_VERSION_EXISTS");
            }

    @Test
    void unauthorizedNamespaceIsRejectedBeforeGitNetwork() {
        assertThatThrownBy(() -> service().prepare(command(), "author", Map.of()))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainForbiddenException.class);
        verify(preflight, never()).inspect(any());
            }

    @Test
    void duplicateRealGitVersionIsRejectedBeforeInsert() {
        var ref = new GitResolvedRef("refs/heads/main", "a".repeat(40),
                Instant.parse("2026-12-06T00:00:00Z"));
        when(preflight.inspect(any())).thenReturn(new PluginGitPreflight.Result("@team/demo", "1.2.3", ref));
        var existingPlugin = mock(Plugin.class);
        when(existingPlugin.getId()).thenReturn(7L);
        when(existingPlugin.getNamespaceId()).thenReturn(1L);
        when(existingPlugin.getStatus()).thenReturn(PluginStatus.ACTIVE);
        when(plugins.findLockedActiveByPackageName("@team/demo"))
                .thenReturn(Optional.of(existingPlugin));
        var existingVersion = mock(PluginVersion.class);
        when(existingVersion.getStatus()).thenReturn(PluginVersionStatus.PUBLISHED);
        when(versions.findByPluginIdAndVersion(7L, "1.2.3"))
                .thenReturn(Optional.of(existingVersion));
        assertThatThrownBy(() -> service().accept(command(), "author",
                Map.of(1L, NamespaceRole.OWNER), null))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting(error -> ((LocalizedDomainException) error).errorCode())
                .isEqualTo("PLUGIN_CONFLICT_VERSION_EXISTS");
            }
}
