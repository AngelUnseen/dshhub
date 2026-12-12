package com.scb.dshhub.controller.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.service.plugin.PluginGitPreviewSource;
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

    private final PluginGitPreviewSource gitSource = mock(PluginGitPreviewSource.class);
    private final PluginPackageArchiveExtractor extractor = new PluginPackageArchiveExtractor(
            new SafeZipExtractor(), limits(), gitSource, gitConfig());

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
        List<PackageEntry> archive = List.of(
                new PackageEntry("package.json", new byte[] {1}, 1, PackageEntries.contentTypeOf("package.json")));
        when(gitSource.preview(any())).thenReturn(new PluginGitPreviewSource.Result(
                new GitResolvedRef("main", "a".repeat(40), Instant.parse("2026-12-09T00:00:00Z")),
                archive));

        var result = extractor.extract(new byte[] {1, 2, 3}, "https://git.example.com/team/demo");

        assertThat(result.isGit()).isTrue();
        assertThat(result.entries()).isEqualTo(archive);
        assertThat(result.repositoryUrl()).isEqualTo("https://git.example.com/team/demo.git");
        assertThat(result.ref().branch()).isEqualTo("main");
    }

    private ArchiveLimits limits() {
        return new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                512L * 1024L, 10, 8L * 1024L * 1024L);
    }

    private GitSourceConfig gitConfig() {
        return GitSourceConfig.from(Map.of(
                "dshhub.plugin.git.allowed-hosts", "git.example.com",
                "dshhub.plugin.git.url-templates", "git.example.com=https://{host}/{path}"));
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
