package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitPreflightResult;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceResolver;
import com.scb.dshhub.domain.plugin.source.GitTransport;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Git 来源与 ZIP 上传走同一条 {@code cordis.patch.yml} 规则。
 *
 * <p>这里只 mock 远端（preflight / exportTree），归档读取与校验全用真实实现，
 * 因此断言的是「仓库根目录缺补丁清单时，预检必须拒绝」这条行为本身。
 */
class PluginGitPreviewSourcePatchTest {

    @TempDir
    Path workRoot;

    private final GitSourceResolver resolver = mock(GitSourceResolver.class);
    private final GitCloneUrl url = new GitCloneUrl("https", "git.example.com", 443, "team/demo",
            "https://git.example.com/team/demo.git");

    private PluginGitPreviewSource source() {
        PluginPackageInspector inspector = new PluginPackageInspector();
        return new PluginGitPreviewSource(resolver,
                new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L, 512L * 1024L, 10,
                        8L * 1024L * 1024L),
                inspector, new PluginMetadataParser(), new PluginIconPrecheck(inspector));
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
                    "{\"name\":\"@team/git-demo\",\"version\":\"1.0.0\",\"dsh\":{\"bundle\":\"index.js\"}}",
                    StandardCharsets.UTF_8);
            if (withPatch) {
                Files.writeString(target.resolve("cordis.patch.yml"), "patch: []\n",
                        StandardCharsets.UTF_8);
            }
            return target;
        }).when(resolver).exportTree(any(), any(), any(), any(Duration.class));
    }

    @Test
    void repositoryWithoutTheCordisPatchFileIsRejected() throws Exception {
        exportTreeWith(false);
        assertThatThrownBy(() -> source().preview(url))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting("errorCode").isEqualTo("PLUGIN_VALIDATION_BUNDLE_PATCH_MISSING");
    }

    @Test
    void repositoryWithTheCordisPatchFilePassesPreview() throws Exception {
        exportTreeWith(true);
        PluginGitPreviewSource.Result result = source().preview(url);
        assertThat(result.packageName()).isEqualTo("@team/git-demo");
        assertThat(result.version()).isEqualTo("1.0.0");
        assertThat(result.sha512()).isNotBlank();
    }

    @Test
    void preflightFailureIsThrownInsteadOfReturnedAsAReport() {
        when(resolver.preflight(any())).thenReturn(
                new GitPreflightResult(false,
                        new GitPreflightResult.Checks(true, false, false, false, false, false, false, false),
                        null, GitTransport.SSH_KEY, "PLUGIN_GIT_HOST_NOT_ALLOWED"));

        assertThatThrownBy(() -> source().preview(url))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting("errorCode").isEqualTo("PLUGIN_GIT_HOST_NOT_ALLOWED");
    }
}
