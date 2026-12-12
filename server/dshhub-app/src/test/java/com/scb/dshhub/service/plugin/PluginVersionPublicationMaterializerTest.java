package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class PluginVersionPublicationMaterializerTest {
    @TempDir Path workRoot;
    private final ObjectStorageService storage = mock(ObjectStorageService.class);

    private PluginPackageMaterializer materializer() {
        PluginMetadataParser parser = new PluginMetadataParser();
        return new PluginPackageMaterializer(storage, new TarGzPackageReader(),
                new PluginPackageInspector(), parser, new PluginPackageValidator(parser),
                new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                        512L * 1024L, 10, 8L * 1024L * 1024L), workRoot);
    }

    private byte[] tarball(String packageName) throws Exception {
        return tarball(packageName, true);
    }

    /** @param withPatch 是否带 {@code cordis.patch.yml}：物化阶段已强制要求它存在 */
    private byte[] tarball(String packageName, boolean withPatch) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var gzip = new GzipCompressorOutputStream(output);
             var tar = new TarArchiveOutputStream(gzip)) {
            byte[] manifest = ("{\"name\":\"" + packageName
                    + "\",\"version\":\"1.0.0\",\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}")
                    .getBytes(StandardCharsets.UTF_8);
            var entry = new TarArchiveEntry("package/package.json");
            entry.setSize(manifest.length);
            tar.putArchiveEntry(entry);
            tar.write(manifest);
            tar.closeArchiveEntry();
            if (withPatch) {
                byte[] patch = "- insert:\n    - id: demo\n      name: demo\n".getBytes(StandardCharsets.UTF_8);
                var patchEntry = new TarArchiveEntry("package/cordis.patch.yml");
                patchEntry.setSize(patch.length);
                tar.putArchiveEntry(patchEntry);
                tar.write(patch);
                tar.closeArchiveEntry();
            }
        }
        return output.toByteArray();
    }

    private PluginVersion version(byte[] bytes) {
        PluginVersion version = PluginVersion.newSubmission(1L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "author");
        ReflectionTestUtils.setField(version, "id", 42L);
        version.setTarballKey("plugin-packages/42/package.tgz");
        version.setSha512(NpmTarballNormalizer.sha512Hex(bytes));
        return version;
    }

    @Test
    void materializationRejectsPackagesWithoutTheDeclaredPatchFile() throws Exception {
        // 预检放过、受理后才被绕过的包（或历史制品）不能在物化阶段进扫描与上架。
        byte[] bytes = tarball("demo", false);
        when(storage.getObject("plugin-packages/42/package.tgz"))
                .thenReturn(new ByteArrayInputStream(bytes));
        assertThatThrownBy(() -> materializer().materializeForScan(version(bytes), "demo"))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.plugin.publish.package.invalid");
    }

    @Test
    void publicationUsesVersionSnapshotWithoutSubmission() throws Exception {
        byte[] bytes = tarball("demo");
        when(storage.getObject("plugin-packages/42/package.tgz"))
                .thenReturn(new ByteArrayInputStream(bytes));
        StagedPackage staged = materializer().materializeForPublication(version(bytes), "demo");
        assertThat(staged.packageName()).isEqualTo("demo");
        assertThat(staged.version()).isEqualTo("1.0.0");
        assertThat(staged.sha512()).isEqualTo(NpmTarballNormalizer.sha512Hex(bytes));
    }

    @Test
    void publicationRejectsChangedBytesAndCoordinates() throws Exception {
        byte[] accepted = tarball("demo");
        byte[] changed = tarball("other");
        when(storage.getObject("plugin-packages/42/package.tgz"))
                .thenAnswer(call -> new ByteArrayInputStream(changed));
        assertThatThrownBy(() -> materializer().materializeForPublication(version(accepted), "demo"))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting("errorCode").isEqualTo("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH");

        when(storage.getObject("plugin-packages/42/package.tgz"))
                .thenAnswer(call -> new ByteArrayInputStream(changed));
        assertThatThrownBy(() -> materializer().materializeForPublication(version(changed), "demo"))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting("errorCode").isEqualTo("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH");
    }

    @Test
    void scanReadsFrozenGitArtifactAndPreservesCommit() throws Exception {
        byte[] bytes = tarball("demo");
        when(storage.getObject("plugin-packages/42/package.tgz"))
                .thenReturn(new ByteArrayInputStream(bytes));
        PluginVersion git = PluginVersion.newSubmission(1L, "1.0.0", PluginSourceType.GIT,
                PluginSubmitSource.GIT, "author");
        ReflectionTestUtils.setField(git, "id", 42L);
        git.setTarballKey("plugin-packages/42/package.tgz");
        git.setSha512(NpmTarballNormalizer.sha512Hex(bytes));
        git.setGitUrl("https://git.example.com/team/demo.git");
        git.setGitCommit("a".repeat(40));
        git.setGitResolvedAt(Instant.parse("2026-12-06T00:00:00Z"));

        StagedPackage staged = materializer().materializeForScan(git, "demo");
        assertThat(staged.hasGitRef()).isTrue();
        assertThat(staged.gitCommit()).isEqualTo("a".repeat(40));
        assertThat(staged.versionId()).isEqualTo(42L);
    }

    @Test
    void scanReadsAcceptedNpmBytesWithoutRegistryDownload() throws Exception {
        byte[] bytes = tarball("demo");
        when(storage.getObject("plugin-packages/42/package.tgz"))
                .thenReturn(new ByteArrayInputStream(bytes));
        PluginVersion npm = PluginVersion.newSubmission(1L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author");
        ReflectionTestUtils.setField(npm, "id", 42L);
        npm.setTarballKey("plugin-packages/42/package.tgz");
        npm.setSha512(NpmTarballNormalizer.sha512Hex(bytes));

        assertThat(materializer().materializeForScan(npm, "demo").sha512())
                .isEqualTo(NpmTarballNormalizer.sha512Hex(bytes));
    }
}
