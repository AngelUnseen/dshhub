package com.scb.dshhub.infra.plugin.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.validation.PackageRawFile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 上传 tgz 的读取：只钉住"读出来的原始条目"与"哪些字节不许进包"。
 *
 * <p>路径归一化、{@code .git} 拒绝、同名折叠都不在这里测——它们在
 * {@code PluginPackageArchiveExtractor#toEntries}，与 zip 共用一份，证据也在那边。
 * 本类只证明：tgz 能被读成原始条目，且符号链接、硬链接、设备节点与超限整包拒绝。
 */
class SafeTarballExtractorTest {

    private static final ArchiveLimits LIMITS =
            new ArchiveLimits(2000, 200L * 1024L * 1024L, 8L * 1024L * 1024L, 512L * 1024L, 10,
                    8L * 1024L * 1024L);

    private final SafeTarballExtractor extractor = new SafeTarballExtractor();

    @Test
    @DisplayName("raw entry names are handed over untouched, package/ root included")
    void keepsRawEntryNames() throws IOException {
        byte[] tgz = tgz(Map.of(
                "package/package.json", "{\"name\":\"demo\"}",
                "package/lib/index.js", "export const x = 1;"));

        List<PackageRawFile> files = read(tgz);

        // 剥不剥 package/ 是转换层的事：读取器改写条目名就会让「传 tgz」与「传 zip」
        // 算出不同的包内清单。
        assertThat(files).extracting(PackageRawFile::path)
                .containsExactlyInAnyOrder("package/package.json", "package/lib/index.js");
        // 字节也必须原样：读的时候就改写内容，等于让「传 tgz」与「传 zip」算出不同的 sha512。
        assertThat(new String(files.stream()
                .filter(file -> file.path().equals("package/lib/index.js"))
                .findFirst().orElseThrow().bytes(), StandardCharsets.UTF_8))
                .isEqualTo("export const x = 1;");
    }

    @Test
    @DisplayName("a symbolic link entry rejects the whole archive")
    void rejectsSymlinks() throws IOException {
        byte[] tgz = tgzWithLink("package/link", "../../etc/passwd", TarArchiveEntry.LF_SYMLINK);

        assertThatThrownBy(() -> read(tgz))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
                    assertThat(String.valueOf(error.details())).contains("SYMLINK");
                });
    }

    @Test
    @DisplayName("a hard link entry is rejected with its own reason, not as a symlink")
    void rejectsHardlinks() throws IOException {
        byte[] tgz = tgzWithLink("package/hard", "package/package.json", TarArchiveEntry.LF_LINK);

        assertThatThrownBy(() -> read(tgz))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
                    assertThat(String.valueOf(error.details())).contains("HARDLINK");
                });
    }

    @Test
    @DisplayName("device nodes and FIFOs reject the whole archive")
    void rejectsSpecialFiles() throws IOException {
        for (byte type : new byte[] {TarArchiveEntry.LF_CHR, TarArchiveEntry.LF_BLK,
                TarArchiveEntry.LF_FIFO}) {
            byte[] tgz = tgzWithLink("package/special", null, type);

            assertThatThrownBy(() -> read(tgz))
                    .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                        assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
                        assertThat(String.valueOf(error.details())).contains("SPECIAL_FILE");
                    });
        }
    }

    @Test
    @DisplayName("bytes that are not gzip are rejected as unreadable")
    void rejectsNonGzipBytes() {
        assertThatThrownBy(() -> read("not a tarball".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
                    assertThat(String.valueOf(error.details())).contains("UNREADABLE");
                });
    }

    @Test
    @DisplayName("a gzip stream with no file entries is rejected instead of becoming an empty package")
    void rejectsEmptyTarball() throws IOException {
        byte[] tgz = tgz(Map.of());

        assertThatThrownBy(() -> read(tgz))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
                    assertThat(String.valueOf(error.details())).contains("EMPTY_ARCHIVE");
                });
    }

    @Test
    @DisplayName("the entry count ceiling is the same number the zip side uses")
    void enforcesEntryCeiling() throws IOException {
        byte[] tgz = tgz(Map.of("a.txt", "a", "b.txt", "b", "c.txt", "c"));
        ArchiveLimits twoEntries = new ArchiveLimits(2, 200L * 1024L * 1024L,
                8L * 1024L * 1024L, 512L * 1024L, 10, 8L * 1024L * 1024L);

        assertThatThrownBy(() -> extractor.read(new ByteArrayInputStream(tgz), twoEntries, tgz.length))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_LIMIT_EXCEEDED");
                    assertThat(String.valueOf(error.details())).contains("maxEntries");
                });
    }

    private List<PackageRawFile> read(byte[] tgz) {
        return extractor.read(new ByteArrayInputStream(tgz), LIMITS, tgz.length);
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

    /** 一个正常条目 + 一条链接/特殊条目：证明拒绝发生在整包层面，而不是"跳过继续"。 */
    private static byte[] tgzWithLink(String name, String target, byte linkFlag) throws IOException {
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
            if (target != null) {
                special.setLinkName(target);
            }
            special.setSize(0);
            tar.putArchiveEntry(special);
            tar.closeArchiveEntry();
        }
        return buffer.toByteArray();
    }
}
