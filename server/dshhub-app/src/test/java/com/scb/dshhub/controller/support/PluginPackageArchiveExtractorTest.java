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
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 来源提取：ZIP 与 Git 共用同一个出口，谁都不解析 {@code package.json}。
 *
 * <p>与技能侧 {@code SkillPackageArchiveExtractorTest} 同角色——只钉住「拿到的是包内文件」，
 * 包内规则由 {@code PluginPackageValidatorTest} 负责。
 */
class PluginPackageArchiveExtractorTest {

    private final GitRepositorySource gitSource = mock(GitRepositorySource.class);
    private final PluginPackageArchiveExtractor extractor = new PluginPackageArchiveExtractor(
            new SafeZipExtractor(), limits(), gitSource);

    @Test
    void zipIsExtractedIntoTheSharedArchiveShape() throws Exception {
        var file = multipart(zip(Map.of(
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
        var file = multipart(zip(Map.of(
                "demo-plugin/package.json", "{\"name\":\"@team/demo\",\"version\":\"1.0.0\"}",
                "demo-plugin/dsh/bundle.yaml", "- remove: demo\n")));

        var result = extractor.extract(file, null);

        assertThat(PackageEntries.findRootFile(result.entries(), "package.json")).isPresent();
        assertThat(PackageEntries.find(result.entries(), "dsh/bundle.yaml")).isPresent();
    }

    @Test
    void windowsBackslashSeparatedNamesAreNormalized() throws Exception {
        var file = multipart(zip(Map.of(
                "demo-plugin\\package.json", "{\"name\":\"@team/demo\",\"version\":\"1.0.0\"}",
                ".\\demo-plugin\\dsh\\bundle.yaml", "- remove: demo\n")));

        var result = extractor.extract(file, null);

        assertThat(PackageEntries.find(result.entries(), "package.json")).isPresent();
        assertThat(PackageEntries.find(result.entries(), "dsh/bundle.yaml")).isPresent();
    }

    @Test
    void emptyFilesAndOsMetadataAreNotFatal() throws Exception {
        var file = multipart(zip(Map.of(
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
    void unsafeEntryNamesAreRejected() throws Exception {
        assertThatThrownBy(() -> extractor.extract(zip(Map.of("../escape.txt", "x")), null))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(String.valueOf(error.details())).contains("PATH_TRAVERSAL"));
        assertThatThrownBy(() -> extractor.extract(zip(Map.of("/etc/passwd", "x")), null))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(String.valueOf(error.details())).contains("ABSOLUTE_PATH"));
        assertThatThrownBy(() -> extractor.extract(zip(Map.of("C:/windows/system32", "x")), null))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(String.valueOf(error.details())).contains("DOS_NAME"));
        assertThatThrownBy(() -> extractor.extract(zip(Map.of("..\\escape.txt", "x")), null))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(String.valueOf(error.details())).contains("PATH_TRAVERSAL"));
    }

    @Test
    void dotSlashAndCollapsedSlashesAreNormalisedNotRejected() throws Exception {
        // 打包工具的习惯写法：修正分隔符，不整包拒绝。
        // 必须带一个根文件，否则 {@code lib/} 会被当成唯一的顶层目录剥掉，测不到归一化。
        var result = extractor.extract(zip(Map.of(
                "package.json", "{\"name\":\"@team/demo\"}",
                "./lib//index.js", "module.exports = 1;")), null);

        assertThat(PackageEntries.find(result.entries(), "lib/index.js")).isPresent();
        assertThat(result.entries()).extracting(PackageEntry::path)
                .doesNotContain("./lib//index.js");
    }

    @Test
    void gitDirectoryInsideTheZipRejectsTheWholeArchive() throws Exception {
        assertThatThrownBy(() -> extractor.extract(zip(Map.of(
                "package.json", "{\"name\":\"@team/demo\"}",
                ".git/config", "[core]")), null))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(String.valueOf(error.details())).contains("GIT_DIRECTORY"));
    }

    @Test
    void submoduleMarkerIsRejectedWhicheverSourceBringsIt() throws Exception {
        assertThatThrownBy(() -> extractor.extract(zip(Map.of(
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
    void osMetadataCommittedToTheRepositoryIsDroppedLikeTheZipSide() {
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

    private ArchiveLimits limits() {
        return new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                512L * 1024L, 10, 8L * 1024L * 1024L);
    }

    private MockMultipartFile multipart(byte[] bytes) {
        return new MockMultipartFile("file", "plugin.zip", "application/zip", bytes);
    }

    private byte[] zip(Map<String, String> entries) throws Exception {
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
}
