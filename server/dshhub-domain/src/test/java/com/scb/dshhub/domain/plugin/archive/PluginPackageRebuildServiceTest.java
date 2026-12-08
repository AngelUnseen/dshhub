package com.scb.dshhub.domain.plugin.archive;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 重建规则的单测：只动 {@code version}、根查找的两级兼容、模板不可用的错误口径。
 *
 * <p>用假装配器而不是 infra 实现，正是这次端口下沉要证明的事——领域重建的规则可以
 * 完全脱离 tar.gz 被验证。
 */
class PluginPackageRebuildServiceTest {

    private static final ArchiveLimits LIMITS = new ArchiveLimits(64, 1024L * 1024L, 512L * 1024L, 256, 10, 1024);

    @Test
    void rewritesOnlyTheVersionFieldAndKeepsEverythingElse() {
        byte[] manifest = "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dsh\":{\"bundle\":\"index.js\"}}"
                .getBytes(StandardCharsets.UTF_8);
        byte[] index = "module.exports = 1;".getBytes(StandardCharsets.UTF_8);
        var assembler = new RecordingAssembler(List.of(
                new PackageArchiveFile("package.json", manifest),
                new PackageArchiveFile("index.js", index)));
        var service = new PluginPackageRebuildService(assembler);

        AssembledTarball rebuilt = service.rebuildWithVersion(assembler.unpackedFiles(), " 2.0.0 ", null);

        List<PackageArchiveFile> files = assembler.assembled;
        assertThat(files).hasSize(2);
        assertThat(text(files.get(0))).contains("\"version\":\"2.0.0\"")
                .contains("\"name\":\"demo\"")
                .contains("\"dsh\":{\"bundle\":\"index.js\"}");
        assertThat(files.get(1).bytes()).isEqualTo(index);
        assertThat(rebuilt.bytes()).isEqualTo("artifact".getBytes(StandardCharsets.UTF_8));
        assertThat(rebuilt.sha512()).isEqualTo("a".repeat(128));
    }

    @Test
    void findsManifestUnderASingleTopLevelDirectory() {
        byte[] manifest = "{\"name\":\"demo\",\"version\":\"1.0.0\"}".getBytes(StandardCharsets.UTF_8);
        var assembler = new RecordingAssembler(List.of(
                new PackageArchiveFile("demo/package.json", manifest),
                new PackageArchiveFile("demo/index.js", new byte[] {1})));
        var service = new PluginPackageRebuildService(assembler);

        service.rebuildWithVersion(assembler.unpackedFiles(), "2.0.0", PluginSourceType.NPM);

        assertThat(text(assembler.assembled.get(0))).contains("\"version\":\"2.0.0\"");
        assertThat(assembler.assembled.get(0).path()).isEqualTo("demo/package.json");
    }

    @Test
    void rejectsPackageWithoutManifest() {
        var assembler = new RecordingAssembler(List.of(
                new PackageArchiveFile("index.js", new byte[] {1})));
        var service = new PluginPackageRebuildService(assembler);

        assertThatThrownBy(() -> service.rebuildWithVersion(assembler.unpackedFiles(), "2.0.0", PluginSourceType.NPM))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING");
                    assertThat(error.details()).containsEntry("sourceType", "npm");
                });
        assertThat(assembler.assembled).isNull();
    }

    @Test
    void rejectsNonObjectManifest() {
        var assembler = new RecordingAssembler(List.of(
                new PackageArchiveFile("package.json", "[1,2,3]".getBytes(StandardCharsets.UTF_8))));
        var service = new PluginPackageRebuildService(assembler);

        assertThatThrownBy(() -> service.rebuildWithVersion(assembler.unpackedFiles(), "2.0.0", PluginSourceType.GIT))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.errorCode()).isEqualTo("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING"));
    }

    @Test
    void rejectsBlankTargetVersionBeforeTouchingTheArchive() {
        var assembler = new RecordingAssembler(List.of(
                new PackageArchiveFile("package.json", "{}".getBytes(StandardCharsets.UTF_8))));
        var service = new PluginPackageRebuildService(assembler);

        assertThatThrownBy(() -> service.rebuildWithVersion(assembler.unpackedFiles(), "   ", null))
                .isInstanceOf(DomainBadRequestException.class);
        assertThat(assembler.assembled).isNull();
    }

    @Test
    void unpacksThroughThePortWhenGivenASteam() {
        byte[] manifest = "{\"version\":\"1.0.0\"}".getBytes(StandardCharsets.UTF_8);
        var assembler = new RecordingAssembler(List.of(
                new PackageArchiveFile("package.json", manifest)));
        var service = new PluginPackageRebuildService(assembler);

        service.rebuildWithVersion(new ByteArrayInputStream(new byte[] {31, -117}), "2.0.0", LIMITS, null);

        assertThat(assembler.unpacked).isTrue();
        assertThat(assembler.unpackLimits).isEqualTo(LIMITS);
        assertThat(text(assembler.assembled.get(0))).contains("\"version\":\"2.0.0\"");
    }

    private static String text(PackageArchiveFile file) {
        return new String(file.bytes(), StandardCharsets.UTF_8);
    }

    private static final class RecordingAssembler implements PluginTarballAssembler {

        private final List<PackageArchiveFile> unpackResult;
        private List<PackageArchiveFile> assembled;
        private boolean unpacked;
        private ArchiveLimits unpackLimits;

        private RecordingAssembler(List<PackageArchiveFile> unpackResult) {
            this.unpackResult = unpackResult;
        }

        private List<PackageArchiveFile> unpackedFiles() {
            return unpackResult;
        }

        @Override
        public List<PackageArchiveFile> unpack(InputStream tarball, ArchiveLimits limits) {
            unpacked = true;
            unpackLimits = limits;
            return unpackResult;
        }

        @Override
        public AssembledTarball assemble(List<PackageArchiveFile> files) {
            assembled = files;
            long bytes = files.stream().mapToLong(PackageArchiveFile::size).sum();
            return new AssembledTarball("artifact".getBytes(StandardCharsets.UTF_8),
                    "a".repeat(128), files.size(), bytes);
        }
    }
}
