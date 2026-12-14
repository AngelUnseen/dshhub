package com.scb.dshhub.controller.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.infra.plugin.git.GitRepositorySource;
import com.scb.dshhub.infra.plugin.git.GitResolvedRef;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.domain.shared.validation.PackageRawFile;
import com.scb.dshhub.infra.plugin.archive.SafeTarballExtractor;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 来源提取：tarball 与 Git 共用同一个出口，谁都不解析 {@code package.json}。
 *
 * <p>与技能侧 {@code SkillPackageArchiveExtractorTest} 同角色——只钉住「拿到的是包内文件」，
 * 包内规则由 {@code PluginPackageValidatorTest} 负责。
 */
class PluginPackageArchiveExtractorTest {

    private final GitRepositorySource gitSource = mock(GitRepositorySource.class);
    private final PluginPackageArchiveExtractor extractor = new PluginPackageArchiveExtractor(
            new SafeTarballExtractor(), limits(), gitSource);

    @Test
    void tarballIsExtractedIntoTheSharedArchiveShape() throws Exception {
        var file = multipart(packageFile(Map.of(
                "package.json", "{\"name\":\"@team/demo\",\"version\":\"1.0.0\"}")));
        var result = extractor.extract(file, null);

        assertThat(result.isGit()).isFalse();
        assertThat(result.repositoryUrl()).isNull();
        assertThat(PackageEntries.find(result.entries(), "package.json")).isPresent();
    }

    @Test
    void missingFileAndMissingRepositoryAreRejected() {
        assertThatThrownBy(() -> extractor.extract((org.springframework.web.multipart.MultipartFile) null, "  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("required");
        assertThatThrownBy(() -> extractor.extract(new byte[0], null))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(gitSource);
    }

    @Test
    void repositoryUrlTakesPrecedenceOverUploadedBytes() {
        // 来源侧只交原始条目（原始 path + 字节）；转成包内文件是抽取器的事。
        List<PackageRawFile> files = List.of(new PackageRawFile(
                "package.json", "{\"name\":\"@team/demo\"}".getBytes(StandardCharsets.UTF_8)));
        when(gitSource.export(any())).thenReturn(export(files));

        var result = extractor.extract(new byte[] {1, 2, 3}, "https://git.example.com/team/demo");

        assertThat(result.isGit()).isTrue();
        assertThat(result.entries()).extracting(PackageEntry::path).containsExactly("package.json");
        assertThat(result.repositoryUrl()).isEqualTo("https://git.example.com/team/demo.git");
        assertThat(result.ref().branch()).isEqualTo("main");
    }

    @Test
    void singleRootDirectoryIsStrippedLikeTheSkillSide() throws Exception {
        // 「右键压缩文件夹」是最常见的上传动作：所有条目都多一层顶层目录。
        var file = multipart(packageFile(Map.of(
                "demo-plugin/package.json", "{\"name\":\"@team/demo\",\"version\":\"1.0.0\"}",
                "demo-plugin/dsh/bundle.yaml", "- remove: demo\n")));

        var result = extractor.extract(file, null);

        assertThat(PackageEntries.findRootFile(result.entries(), "package.json")).isPresent();
        assertThat(PackageEntries.find(result.entries(), "dsh/bundle.yaml")).isPresent();
    }

    @Test
    void windowsBackslashSeparatedNamesAreNormalized() {
        // Windows 侧清单/仓库索引里的反斜杠是习惯不是攻击：修正成 `/`，不整包拒绝。
        // 同样走原始清单入口——tar 写入器交给我们的已经是 `/`。
        when(gitSource.export(any())).thenReturn(export(List.of(
                new PackageRawFile("package.json", "{\"name\":\"@team/demo\"}".getBytes(StandardCharsets.UTF_8)),
                new PackageRawFile(".\\dsh\\bundle.yaml", "- remove: demo".getBytes(StandardCharsets.UTF_8)))));

        var result = extractor.extract((byte[]) null, "https://git.example.com/team/demo");

        assertThat(PackageEntries.find(result.entries(), "dsh/bundle.yaml")).isPresent();
        assertThat(result.entries()).extracting(PackageEntry::path).doesNotContain(".\\dsh\\bundle.yaml");
    }

    @Test
    void emptyFilesAndOsMetadataAreNotFatal() throws Exception {
        var file = multipart(packageFile(Map.of(
                "package.json", "{\"name\":\"@team/demo\",\"version\":\"1.0.0\"}",
                "dist/placeholder.js", "",
                "__MACOSX/._package.json", "junk",
                "dist/.DS_Store", "junk")));

        var result = extractor.extract(file, null);

        assertThat(PackageEntries.find(result.entries(), "dist/placeholder.js")).isPresent();
        assertThat(PackageEntries.find(result.entries(), "__MACOSX/._package.json")).isEmpty();
        assertThat(PackageEntries.find(result.entries(), "dist/.DS_Store")).isEmpty();
    }

    @Test
    void unsafeEntryNamesAreRejectedWhicheverSourceBringsThem() {
        // 越界条目在这条路径上钉，而不是在 tarball 夹具上：`TarArchiveEntry` 的写入器会把
        // 前导 `/`、盘符前缀和 `..` 段归一掉，夹具根本造不出恶意条目。Git 来源交的是原始清单，
        // 而两条来源共用 `toEntries`——规则与 reason 映射在这里各验一次。
        assertUnsafeEntryNameIsRejected("/etc/passwd", "ABSOLUTE_PATH");
        assertUnsafeEntryNameIsRejected("C:/windows/system32", "DOS_NAME");
        assertUnsafeEntryNameIsRejected("../escape.txt", "PATH_TRAVERSAL");
        assertUnsafeEntryNameIsRejected("..\\escape.txt", "PATH_TRAVERSAL");
        assertUnsafeEntryNameIsRejected("a\0b.txt", "NUL_BYTE");
    }

    private void assertUnsafeEntryNameIsRejected(String entryName, String reason) {
        when(gitSource.export(any())).thenReturn(export(List.of(new PackageRawFile(
                entryName, "x".getBytes(StandardCharsets.UTF_8)))));

        assertThatThrownBy(() -> extractor.extract((byte[]) null, "https://git.example.com/team/demo"))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(String.valueOf(error.details())).contains(reason));
    }

    @Test
    void dotSlashAndCollapsedSlashesAreNormalisedNotRejected() {
        // 打包工具的习惯写法：修正分隔符，不整包拒绝。
        // 走原始清单入口：tar 写入器会把这些写法先归一掉，夹具里造不出来（造出来也证明不了本类的归一化）。
        when(gitSource.export(any())).thenReturn(export(List.of(
                new PackageRawFile("package.json", "{\"name\":\"@team/demo\"}".getBytes(StandardCharsets.UTF_8)),
                new PackageRawFile("./lib//index.js", "module.exports = 1;".getBytes(StandardCharsets.UTF_8)))));

        var result = extractor.extract((byte[]) null, "https://git.example.com/team/demo");

        assertThat(PackageEntries.find(result.entries(), "lib/index.js")).isPresent();
        assertThat(result.entries()).extracting(PackageEntry::path)
                .doesNotContain("./lib//index.js");
    }

    @Test
    void gitDirectoryInsideThePackageRejectsTheWholeArchive() throws Exception {
        assertThatThrownBy(() -> extractor.extract(packageFile(Map.of(
                "package.json", "{\"name\":\"@team/demo\"}",
                ".git/config", "[core]")), null))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(String.valueOf(error.details())).contains("GIT_DIRECTORY"));
    }

    @Test
    void submoduleMarkerIsRejectedWhicheverSourceBringsIt() throws Exception {
        assertThatThrownBy(() -> extractor.extract(packageFile(Map.of(
                "package.json", "{\"name\":\"@team/demo\"}",
                ".gitmodules", "[submodule \"x\"]")), null))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(String.valueOf(error.details())).contains("SUBMODULE"));

        when(gitSource.export(any())).thenReturn(export(List.of(new PackageRawFile(".gitmodules",
                "[submodule \"x\"]".getBytes(StandardCharsets.UTF_8)))));

        assertThatThrownBy(() -> extractor.extract((byte[]) null, "https://git.example.com/team/demo"))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(String.valueOf(error.details())).contains("SUBMODULE"));
    }

    @Test
    void osMetadataCommittedToTheRepositoryIsDroppedLikeTheUploadSide() {
        // 同一个仓库：填地址与传 zip 必须得到同一份清单，否则 .DS_Store 会被打进制品、算出另一个 sha512。
        when(gitSource.export(any())).thenReturn(export(List.of(
                new PackageRawFile("package.json", "{\"name\":\"@team/demo\"}".getBytes(StandardCharsets.UTF_8)),
                new PackageRawFile(".DS_Store", "junk".getBytes(StandardCharsets.UTF_8)),
                new PackageRawFile("dist/._icon.png", "junk".getBytes(StandardCharsets.UTF_8)))));

        var result = extractor.extract((byte[]) null, "https://git.example.com/team/demo");

        assertThat(result.entries()).extracting(PackageEntry::path).containsExactly("package.json");
    }

    @Test
    void gitRootIsThePackageRootSoTheSingleDirectoryIsNotStripped() {
        // 与 zip 侧刻意不同：PRD §6.4 规定插件包位于仓库根目录，剥离顶层目录会让根判定漂移。
        when(gitSource.export(any())).thenReturn(export(List.of(new PackageRawFile("plugin/package.json",
                "{\"name\":\"@team/demo\"}".getBytes(StandardCharsets.UTF_8)))));

        var result = extractor.extract((byte[]) null, "https://git.example.com/team/demo");

        assertThat(result.entries()).extracting(PackageEntry::path).containsExactly("plugin/package.json");
    }

    /** 一次成功的导出：ref/canonicalUrl 固定，只换文件清单。 */
    private static GitRepositorySource.Export export(List<PackageRawFile> files) {
        return new GitRepositorySource.Export(
                new GitResolvedRef("main", "a".repeat(40), Instant.parse("2026-12-09T00:00:00Z")),
                "https://git.example.com/team/demo.git", files);
    }

    @Test
    void npmPackTarballHasItsPackageRootStripped() throws Exception {
        // 作者最自然的动作是 `npm pack`：条目全在 `package/` 根下。剥掉这一层之后，
        // 包内清单必须与「把产物目录压成 zip」完全一致，否则同一个包会算出两个 sha512。
        var result = extractor.extract(tgz(Map.of(
                "package/package.json", "{\"name\":\"@team/demo\",\"version\":\"1.0.0\"}",
                "package/lib/index.js", "export const x = 1;")), null);

        assertThat(PackageEntries.findRootFile(result.entries(), "package.json")).isPresent();
        assertThat(PackageEntries.find(result.entries(), "lib/index.js")).isPresent();
        assertThat(result.entries()).extracting(PackageEntry::path).doesNotContain("package/package.json");
    }

    @Test
    void tarballWithoutPackageRootIsAcceptedToo() throws Exception {
        // `tar czf pkg.tgz .` 也常被当成"同一个包"：没有 package/ 根的 tar 同样是产物，
        // 认载体只看字节头，条目布局交给统一归一化。
        var result = extractor.extract(tgz(Map.of(
                "package.json", "{\"name\":\"@team/demo\",\"version\":\"1.0.0\"}",
                "lib/index.js", "export const x = 1;")), null);

        assertThat(PackageEntries.findRootFile(result.entries(), "package.json")).isPresent();
        assertThat(PackageEntries.find(result.entries(), "lib/index.js")).isPresent();
    }

    @Test
    void aZipIsRejectedWithItsOwnCodeInsteadOfAnUnsafeArchive() throws Exception {
        // 合法 zip 不是「包不安全」：作者要做的只是 npm pack。两者都是 400，
        // 但分开的码才给出对的下一步（前端按 errorCode 取文案，不看 details.reason）。
        byte[] zip = zipBytes(Map.of("package.json", "{}"));

        assertThatThrownBy(() -> extractor.extract(zip, null))
                .isInstanceOfSatisfying(LocalizedDomainException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_PACKAGE_TGZ_REQUIRED");
                    assertThat(String.valueOf(error.details())).contains("ZIP_NOT_ACCEPTED");
                });
    }

    @Test
    void bytesThatAreNeitherZipNorGzipAreRejectedWithoutGuessing() {
        assertThatThrownBy(() -> extractor.extract(new byte[] {'R', 'a', 'r', '!'}, null))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(String.valueOf(error.details())).contains("UNREADABLE"));
    }

    private ArchiveLimits limits() {
        return new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                512L * 1024L, 10, 8L * 1024L * 1024L);
    }

    private MockMultipartFile multipart(byte[] bytes) {
        // 上传通道只收 npm pack 的 tarball：文件名与 MIME 都按真实产物写，
        // 免得夹具比线上宽松（服务端只认字节头，但测试也该说同一种话）。
        return new MockMultipartFile("file", "plugin.tgz", "application/gzip", bytes);
    }

    /** 一份 zip：只为证明它会被 `PLUGIN_PACKAGE_TGZ_REQUIRED` 拒，不再作为可用载体。 */
    private byte[] zipBytes(Map<String, String> entries) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    /** 上传的包字节：一份 npm 风格的 tarball。 */
    private byte[] packageFile(java.util.Map<String, String> entries) throws Exception {
        return tgz(entries);
    }

    /** 一份 npm 风格的 tarball：gzip + tar，条目名原样保留（`package/` 根或平铺都可以）。 */
    private byte[] tgz(Map<String, String> entries) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(output);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                byte[] payload = entry.getValue().getBytes(StandardCharsets.UTF_8);
                TarArchiveEntry tarEntry = new TarArchiveEntry(entry.getKey());
                tarEntry.setSize(payload.length);
                tarEntry.setMode(0644);
                tar.putArchiveEntry(tarEntry);
                tar.write(payload);
                tar.closeArchiveEntry();
            }
        }
        return output.toByteArray();
    }
}
