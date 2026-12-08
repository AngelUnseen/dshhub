package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitErrors;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.GitSourceResolver;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PluginGitPreflightTest {
    private static final String COMMIT = "a".repeat(40);

    private GitCloneUrl url() {
        var config = GitSourceConfig.from(Map.of(
                GitSourceConfig.PREFIX + "allowed-hosts", "git.corp",
                GitSourceConfig.PREFIX + "url-templates", "git.corp=ssh://git@git.corp:2222/{path}"));
        return GitCloneUrl.parse("git@git.corp:team/demo.git", config);
    }

    @Test
    void resolvesActualPackageCoordinatesBeforePersistence() throws Exception {
        var resolver = mock(GitSourceResolver.class);
        var ref = new GitResolvedRef("refs/heads/main", COMMIT, Instant.parse("2026-12-06T00:00:00Z"));
        when(resolver.resolve(any())).thenReturn(ref);
        when(resolver.exportTree(any(), any(), any(), any())).thenAnswer(call -> {
            var target = (java.nio.file.Path) call.getArgument(2);
            Files.createDirectories(target);
            Files.writeString(target.resolve("package.json"),
                    "{\"name\":\"@team/demo\",\"version\":\"1.2.3\",\"dsh\":{\"bundle\":\"dist/index.js\"}}");
            return target;
        });
        var preflight = new PluginGitPreflight(resolver,
                new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                        512L * 1024L, 10, 8L * 1024L * 1024L),
                new PluginPackageInspector(),
                new PluginMetadataParser());
        var result = preflight.inspect(url());
        assertThat(result.packageName()).isEqualTo("@team/demo");
        assertThat(result.version()).isEqualTo("1.2.3");
        assertThat(result.ref()).isEqualTo(ref);
        assertThat(result.tarball()).isNotEmpty();
        assertThat(result.sha512()).matches("[0-9a-f]{128}");
        assertThat(java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-512").digest(result.tarball())))
                .isEqualTo(result.sha512());
        verify(resolver).exportTree(any(), any(), any(), any());
    }

    @Test
    void invalidRootPackageFailsBeforePersistence() throws Exception {
        var resolver = mock(GitSourceResolver.class);
        when(resolver.resolve(any())).thenReturn(new GitResolvedRef(
                "refs/heads/main", COMMIT, Instant.parse("2026-12-06T00:00:00Z")));
        when(resolver.exportTree(any(), any(), any(), any())).thenAnswer(call -> {
            var target = (java.nio.file.Path) call.getArgument(2);
            Files.createDirectories(target);
            Files.writeString(target.resolve("package.json"), "{\"name\":\"demo\",\"version\":\"1.2.3\"}");
            return target;
        });
        var preflight = new PluginGitPreflight(resolver,
                new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                        512L * 1024L, 10, 8L * 1024L * 1024L),
                new PluginPackageInspector(),
                new PluginMetadataParser());
        assertThatThrownBy(() -> preflight.inspect(url()))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting(error -> ((LocalizedDomainException) error).errorCode())
                .isEqualTo(GitErrors.PACKAGE_NOT_FOUND);
    }

    @Test
    void rootPackageWithoutDshBundleUsesTheSameFixedMessage() throws Exception {
        var resolver = mock(GitSourceResolver.class);
        when(resolver.resolve(any())).thenReturn(new GitResolvedRef(
                "refs/heads/main", COMMIT, Instant.parse("2026-12-06T00:00:00Z")));
        when(resolver.exportTree(any(), any(), any(), any())).thenAnswer(call -> {
            var target = (java.nio.file.Path) call.getArgument(2);
            Files.createDirectories(target);
            Files.writeString(target.resolve("package.json"),
                    "{\"name\":\"@team/demo\",\"version\":\"1.2.3\"}");
            return target;
        });
        var preflight = new PluginGitPreflight(resolver,
                new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                        512L * 1024L, 10, 8L * 1024L * 1024L),
                new PluginPackageInspector(),
                new PluginMetadataParser());

        assertThatThrownBy(() -> preflight.inspect(url()))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting(error -> ((LocalizedDomainException) error).errorCode())
                .isEqualTo(GitErrors.PACKAGE_NOT_FOUND);
        assertThat(GitErrors.PACKAGE_NOT_FOUND_MESSAGE).contains("根");
    }

    @Test
    @DisplayName("the fingerprint is the resolver's ref, never a clock-invented timestamp")
    void resolvedAtComesFromTheResolver() throws Exception {
        var resolver = mock(GitSourceResolver.class);
        var ref = new GitResolvedRef("refs/heads/main", COMMIT, Instant.parse("2026-12-02T00:00:00Z"));
        when(resolver.resolve(any())).thenReturn(ref);
        when(resolver.exportTree(any(), any(), any(), any())).thenAnswer(call -> {
            var target = (java.nio.file.Path) call.getArgument(2);
            Files.createDirectories(target);
            Files.writeString(target.resolve("package.json"),
                    "{\"name\":\"@team/demo\",\"version\":\"1.2.3\",\"dsh\":{\"bundle\":\"index.js\"}}");
            return target;
        });
        var preflight = new PluginGitPreflight(resolver,
                new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                        512L * 1024L, 10, 8L * 1024L * 1024L),
                new PluginPackageInspector(),
                new PluginMetadataParser());

        assertThat(preflight.inspect(url()).ref().resolvedAt()).isEqualTo(ref.resolvedAt());
    }
}
