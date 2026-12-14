package com.scb.dshhub.controller.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.infra.plugin.archive.SafeTarballExtractor;
import com.scb.dshhub.infra.plugin.git.GitPreflightResult;
import com.scb.dshhub.infra.plugin.git.GitRepositoryExporter;
import com.scb.dshhub.infra.plugin.git.GitResolvedRef;
import com.scb.dshhub.infra.plugin.git.GitSourceConfig;
import com.scb.dshhub.infra.plugin.git.GitSourceResolver;
import com.scb.dshhub.infra.plugin.git.GitTransport;
import com.scb.dshhub.service.plugin.PluginPackagePreviewService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Git 来源与 ZIP 上传走同一条「声明的补丁文件必须存在」规则。
 *
 * <p>这里只 mock 远端传输（preflight / exportTree），地址解析、临时目录、树读取、归档读取、
 * 清单解析与包校验全用真实实现，因此断言的是「仓库里缺声明的补丁文件时，预览必须拒绝」这条行为本身。
 * 这些基础设施动作已全部收在 {@link GitRepositoryExporter}（infra），本测试只是它的消费方。
 */
class PluginGitSourceExtractionTest {

    @TempDir
    Path workRoot;

    private final GitSourceResolver resolver = mock(GitSourceResolver.class);
    private final String repositoryUrl = "https://git.example.com/team/demo";
    private final PluginMetadataParser parser = new PluginMetadataParser();
    private final PluginPackageValidator validator = new PluginPackageValidator(parser);

    private ArchiveLimits limits() {
        return new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                512L * 1024L, 10, 8L * 1024L * 1024L);
    }

    private PluginPackageArchiveExtractor extractor() {
        ArchiveLimits limits = limits();
        return new PluginPackageArchiveExtractor(new SafeTarballExtractor(),
                limits, new GitRepositoryExporter(resolver, gitConfig(), limits));
    }

    /** 只放开示例 host：其它 host 仍按白名单拒绝，避免测试绕过真实闸门。 */
    private GitSourceConfig gitConfig() {
        return GitSourceConfig.from(java.util.Map.of(
                "dshhub.plugin.git.allowed-hosts", "git.example.com",
                "dshhub.plugin.git.url-templates", "git.example.com=https://{host}/{path}"));
    }

    private PluginPackagePreviewService preview() {
        return new PluginPackagePreviewService(validator);
    }

    /** 远端导出一棵只有 {@code package.json}（+ 可选补丁清单）的树。 */
    private void exportTreeWith(boolean withPatch) throws Exception {
        GitPreflightResult.Checks checks = new GitPreflightResult.Checks(
                true, true, true, true, true, true, true, true);
        when(resolver.preflight(any())).thenReturn(
                GitPreflightResult.success(checks,
                        new GitResolvedRef("main", "a".repeat(40), java.time.Instant.parse("2026-12-09T00:00:00Z"))));
        doAnswer(invocation -> {
            Path target = invocation.getArgument(2);
            Files.createDirectories(target);
            Files.writeString(target.resolve("package.json"),
                    "{\"name\":\"@team/git-demo\",\"version\":\"1.0.0\",\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}",
                    StandardCharsets.UTF_8);
            if (withPatch) {
                Files.writeString(target.resolve("cordis.patch.yml"),
                        "- insert:\n    - id: demo\n      name: '@team/git-demo'\n",
                        StandardCharsets.UTF_8);
            }
            return target;
        }).when(resolver).exportTree(any(), any(), any(), any(Duration.class));
    }

    private PluginPackageArchiveExtractor.ExtractionResult extract() {
        return extractor().extract((byte[]) null, repositoryUrl);
    }

    @Test
    void repositoryWithoutTheDeclaredPatchIsRejectedByPreview() throws Exception {
        exportTreeWith(false);

        var extraction = extract();
        var manifest = com.scb.dshhub.domain.shared.validation.PackageEntries.findRootFile(
                extraction.entries(), "package.json").orElseThrow();

        assertThat(validator.validate(extraction.entries(), parser.parse(manifest.content())).errors())
                .anyMatch(error -> error.startsWith("Missing bundle patch file:"));
        assertThatThrownBy(() -> preview().preview(extraction.entries()))
                .isInstanceOf(LocalizedDomainException.class)
                .hasMessageContaining("error.plugin.publish.package.invalid");
    }

    @Test
    void repositoryWithTheDeclaredPatchPreviewsItsPackageDefaults() throws Exception {
        exportTreeWith(true);

        var extraction = extract();
        var response = preview().preview(extraction.entries());

        assertThat(extraction.isGit()).isTrue();
        assertThat(extraction.ref().commit()).isEqualTo("a".repeat(40));
        assertThat(extraction.repositoryUrl()).isEqualTo("https://git.example.com/team/demo.git");
        assertThat(response.name()).isEqualTo("@team/git-demo");
        assertThat(response.version()).isEqualTo("1.0.0");
        assertThat(response.displayName()).isEqualTo("@team/git-demo");
    }

    @Test
    void preflightFailureIsThrownInsteadOfReturnedAsAReport() {
        when(resolver.preflight(any())).thenReturn(
                new GitPreflightResult(false,
                        new GitPreflightResult.Checks(true, false, false, false, false, false, false, false),
                        null, GitTransport.SSH_KEY, "PLUGIN_GIT_HOST_NOT_ALLOWED"));

        assertThatThrownBy(this::extract)
                .isInstanceOf(LocalizedDomainException.class)
                .extracting("errorCode").isEqualTo("PLUGIN_GIT_HOST_NOT_ALLOWED");
    }
}
