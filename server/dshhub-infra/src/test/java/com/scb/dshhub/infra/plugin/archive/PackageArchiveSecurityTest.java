package com.scb.dshhub.infra.plugin.archive;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.validation.PackageRawFile;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 安全解包与规范化（design §7.6 / §9.1）。
 *
 * <p>覆盖 tarball 侧必须"整包拒绝"的输入：缺 {@code package/} 根、符号链接、特殊文件、
 * 路径穿越与压缩比失控。路径归一化、系统垃圾跳过与 {@code .git} 拒绝已收归
 * {@code PluginPackageArchiveExtractor#toEntries}，对应断言在
 * {@code PluginPackageArchiveExtractorTest}——规则搬家，证据跟着搬。
 *
 * <p>zip 侧曾在这里钉住压缩比与条目名校验。上传只收 npm pack 的 tarball 之后，zip 读取器
 * 连同它的断言一并下线：留着一个没人调用的安全读取器，比没有它更危险。压缩比这条证据
 * 因此改挂在 tarball 上——上限判定仍在 {@code BoundedEntryReader}。
 */
class PackageArchiveSecurityTest {

    private static final ArchiveLimits LIMITS =
            new ArchiveLimits(2000, 200L * 1024L * 1024L, 8L * 1024L * 1024L, 512L * 1024L, 10,
                    8L * 1024L * 1024L);

    private final TarGzPackageReader tarReader = new TarGzPackageReader();
    private final SafeTarballExtractor tarballExtractor = new SafeTarballExtractor();
    private final NpmTarballNormalizer normalizer = new NpmTarballNormalizer();

    @Test
    @DisplayName("a well-formed tarball exposes its package/ content")
    void readsPackageRootedTarball() throws IOException {
        byte[] tarball = tgz(Map.of(
                "package/package.json", "{\"name\":\"demo\"}",
                "package/README.md", "# demo",
                "package/lib/index.js", "module.exports = 1;"));

        List<PackageEntry> archive = tarReader.read(new ByteArrayInputStream(tarball), LIMITS);

        assertThat(PackageEntries.fileCount(archive)).isEqualTo(3);
        assertThat(PackageEntries.findRootFile(archive, "package.json")).isPresent();
        assertThat(PackageEntries.findReadme(archive)).isPresent();
        assertThat(new String(PackageEntries.find(archive, "lib/index.js").orElseThrow().content(),
                StandardCharsets.UTF_8)).isEqualTo("module.exports = 1;");
    }

    @Test
    @DisplayName("an entry outside package/ is rejected instead of skipped")
    void rejectsMissingPackageRoot() throws IOException {
        byte[] tarball = tgz(Map.of("index.js", "module.exports = 1;"));

        assertThatThrownBy(() -> tarReader.read(new ByteArrayInputStream(tarball), LIMITS))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
                    assertThat(String.valueOf(error.details())).contains("UNPACK_FAILED");
                });
    }

    @Test
    @DisplayName("a symbolic link entry rejects the whole tarball")
    void rejectsSymlinkEntries() throws IOException {
        byte[] tarball = tgzWithSymlink("package/link", "../../etc/passwd");

        assertThatThrownBy(() -> tarReader.read(new ByteArrayInputStream(tarball), LIMITS))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
                    assertThat(String.valueOf(error.details())).contains("SYMLINK");
                });
    }

    @Test
    @DisplayName("a FIFO entry rejects the whole tarball")
    void rejectsFifoEntries() throws IOException {
        byte[] tarball = tgzWithSpecialFile("package/pipe", TarArchiveEntry.LF_FIFO);

        assertThatThrownBy(() -> tarReader.read(new ByteArrayInputStream(tarball), LIMITS))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
                    assertThat(String.valueOf(error.details())).contains("SPECIAL_FILE");
                });
    }

    @Test
    @DisplayName("a character device entry rejects the whole tarball")
    void rejectsCharacterDeviceEntries() throws IOException {
        byte[] tarball = tgzWithSpecialFile("package/tty", TarArchiveEntry.LF_CHR);

        assertThatThrownBy(() -> tarReader.read(new ByteArrayInputStream(tarball), LIMITS))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
                    assertThat(String.valueOf(error.details())).contains("SPECIAL_FILE");
                });
    }

    @Test
    @DisplayName("a block device entry rejects the whole tarball")
    void rejectsBlockDeviceEntries() throws IOException {
        byte[] tarball = tgzWithSpecialFile("package/sda", TarArchiveEntry.LF_BLK);

        assertThatThrownBy(() -> tarReader.read(new ByteArrayInputStream(tarball), LIMITS))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
                    assertThat(String.valueOf(error.details())).contains("SPECIAL_FILE");
                });
    }

    @Test
    @DisplayName("a parent-directory reference inside package/ rejects the tarball")
    void rejectsPathTraversal() throws IOException {
        byte[] tarball = tgz(Map.of("package/../evil.txt", "x"));

        assertThatThrownBy(() -> tarReader.read(new ByteArrayInputStream(tarball), LIMITS))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
                    assertThat(String.valueOf(error.details())).contains("PATH_TRAVERSAL");
                });
    }

    @Test
    @DisplayName("normalisation is deterministic and stays readable by the tar reader")
    void normalisationIsDeterministicAndReadable() throws IOException {
        List<PackageEntry> archive = tarReader.read(new ByteArrayInputStream(tgz(Map.of(
                "package/package.json", "{\"name\":\"demo\",\"version\":\"1.0.0\"}",
                "package/index.js", "module.exports = 1;"))), LIMITS);

        NpmTarballNormalizer.NormalizedTarball first = normalizer.normalize(archive);
        NpmTarballNormalizer.NormalizedTarball second = normalizer.normalize(archive);

        assertThat(first.sha512()).isEqualTo(second.sha512()).hasSize(128);
        assertThat(first.bytes()).isEqualTo(second.bytes());
        assertThat(first.entryCount()).isEqualTo(2);
        assertThat(first.uncompressedBytes()).isPositive();
        assertThat(PackageEntries.findRootFile(
                tarReader.read(new ByteArrayInputStream(first.bytes()), LIMITS), "package.json")).isPresent();
    }

    @Test
    @DisplayName("a tarball whose expansion ratio blows up is rejected while reading")
    void tarballRejectsExpansionRatioBomb() throws IOException {
        // 1 MiB 的零字节压缩后只有几百字节：压缩比闸门必须在读取时命中，而不是等整包进了堆再判。
        // 上限判定在 BoundedEntryReader，压 bomb 这条证据不能随 zip 一起删。
        String zeros = new String(new byte[1024 * 1024], StandardCharsets.ISO_8859_1);
        byte[] tarball = tgz(Map.of("package/bomb.bin", zeros));

        assertThatThrownBy(() -> tarballExtractor.read(
                new ByteArrayInputStream(tarball), LIMITS, tarball.length))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_LIMIT_EXCEEDED");
                    assertThat(String.valueOf(error.details())).contains("maxRatio");
                });
    }

    private static byte[] tgz(Map<String, String> entries) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(buffer);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (Map.Entry<String, String> entry : new LinkedHashMap<>(entries).entrySet()) {
                byte[] payload = entry.getValue().getBytes(StandardCharsets.UTF_8);
                TarArchiveEntry tarEntry = new TarArchiveEntry(entry.getKey());
                tarEntry.setSize(payload.length);
                tarEntry.setMode(0644);
                tar.putArchiveEntry(tarEntry);
                tar.write(payload);
                tar.closeArchiveEntry();
            }
        }
        return buffer.toByteArray();
    }

    private static byte[] tgzWithSymlink(String name, String target) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(buffer);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            byte[] payload = "{\"name\":\"demo\"}".getBytes(StandardCharsets.UTF_8);
            TarArchiveEntry manifest = new TarArchiveEntry("package/package.json");
            manifest.setSize(payload.length);
            tar.putArchiveEntry(manifest);
            tar.write(payload);
            tar.closeArchiveEntry();

            TarArchiveEntry link = new TarArchiveEntry(name, TarArchiveEntry.LF_SYMLINK);
            link.setLinkName(target);
            link.setSize(0);
            tar.putArchiveEntry(link);
            tar.closeArchiveEntry();
        }
        return buffer.toByteArray();
    }

    private static byte[] tgzWithSpecialFile(String name, byte linkFlag) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(buffer);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            byte[] payload = "{\"name\":\"demo\"}".getBytes(StandardCharsets.UTF_8);
            TarArchiveEntry manifest = new TarArchiveEntry("package/package.json");
            manifest.setSize(payload.length);
            tar.putArchiveEntry(manifest);
            tar.write(payload);
            tar.closeArchiveEntry();

            TarArchiveEntry special = new TarArchiveEntry(name, linkFlag);
            special.setSize(0);
            tar.putArchiveEntry(special);
            tar.closeArchiveEntry();
        }
        return buffer.toByteArray();
    }

}
