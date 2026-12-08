package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.source.NpmPackageMetadata;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.source.TarballRef;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;

class PluginNpmPreflightTest {
    private NpmRegistryPort registry = mock(NpmRegistryPort.class);
    private final Instant now = Instant.parse("2026-12-06T00:00:00Z");

    private PluginNpmPreflight preflight() {
        return new PluginNpmPreflight(registry, new TarGzPackageReader(),
                new PluginPackageInspector(), new PluginMetadataParser(), new ArchiveLimits(2000, 50L * 1024L * 1024L,
                8L * 1024L * 1024L, 512L * 1024L, 10, 8L * 1024L * 1024L));
    }

    private byte[] tarball(String manifest) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var gzip = new GzipCompressorOutputStream(output);
             var tar = new TarArchiveOutputStream(gzip)) {
            byte[] bytes = manifest.getBytes(StandardCharsets.UTF_8);
            var entry = new TarArchiveEntry("package/package.json");
            entry.setSize(bytes.length);
            tar.putArchiveEntry(entry);
            tar.write(bytes);
            tar.closeArchiveEntry();
        }
        return output.toByteArray();
    }

    private void provide(byte[] bytes) {
        when(registry.resolveLatest("demo")).thenReturn(new NpmPackageMetadata(
                "demo", "1.0.0", Map.of("latest", "1.0.0"), "https://example.invalid/demo.tgz",
                "sha1", Map.of(), List.of()));
        when(registry.downloadTarball(eq("demo"), eq("1.0.0"), any(Path.class)))
                .thenAnswer(call -> {
                    Path target = call.getArgument(2);
                    Files.write(target, bytes);
                    return new TarballRef(target, bytes.length, NpmTarballNormalizer.sha512Hex(bytes));
                });
    }

    @Test
    void downloadsAndChecksFrozenArtifactOnce() throws Exception {
        byte[] bytes = tarball("""
                {"name":"demo","version":"1.0.0","dsh":{"bundle":"index.js"}}
                """);
        provide(bytes);
        var prepared = preflight().inspect("demo", now);
        assertThat(prepared.version()).isEqualTo("1.0.0");
        assertThat(prepared.tarball()).containsExactly(bytes);
        assertThat(prepared.sha512()).isEqualTo(NpmTarballNormalizer.sha512Hex(bytes));
        verify(registry, times(1)).resolveLatest("demo");
        verify(registry, times(1)).downloadTarball(eq("demo"), eq("1.0.0"), any(Path.class));
    }

    @Test
    void coordinateMismatchFailsBeforeAcceptance() throws Exception {
        provide(tarball("""
                {"name":"demo","version":"2.0.0","dsh":{"bundle":"index.js"}}
                """));
        assertThatThrownBy(() -> preflight().inspect("demo", now))
                .isInstanceOf(LocalizedDomainException.class);
    }
}
