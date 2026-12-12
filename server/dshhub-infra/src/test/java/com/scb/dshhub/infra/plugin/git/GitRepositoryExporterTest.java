package com.scb.dshhub.infra.plugin.git;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 导出形状的边界：地址归一、预检失败必须抛、树读取跳过 {@code .git}。
 *
 * <p>只 mock 传输（preflight / exportTree）；地址解析与树遍历用真实实现——这两步正是 infra
 * 自己的责任，不该再被上层替它做一遍。
 */
class GitRepositoryExporterTest {

    @TempDir
    Path workRoot;

    private final GitSourceResolver resolver = mock(GitSourceResolver.class);

    private GitRepositoryExporter exporter() {
        return new GitRepositoryExporter(resolver, config(), limits());
    }

    private GitSourceConfig config() {
        return GitSourceConfig.from(Map.of(
                "dshhub.plugin.git.allowed-hosts", "git.example.com",
                "dshhub.plugin.git.url-templates", "git.example.com=ssh://git@git.example.com:2222/{path}"));
    }

    private ArchiveLimits limits() {
        return new ArchiveLimits(2000, 50L * 1024L * 1024L, 8L * 1024L * 1024L,
                512L * 1024L, 10, 8L * 1024L * 1024L);
    }

    @Test
    void hostOutsideTheAllowListIsRejectedBeforeAnyNetworkCall() {
        assertThatThrownBy(() -> exporter().check("https://git.other.com/team/demo"))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting("errorCode").isEqualTo("PLUGIN_GIT_HOST_NOT_ALLOWED");
    }

    @Test
    void exportCarriesTheResolvedRefAndTheCanonicalUrl() throws Exception {
        stubTree(Map.of("package.json", "{\"name\":\"@team/demo\"}", ".git/config", "[core]"));

        var export = exporter().export("https://git.example.com/team/demo");

        assertThat(export.ref().branch()).isEqualTo("main");
        assertThat(export.ref().commit()).isEqualTo("a".repeat(40));
        assertThat(export.canonicalUrl()).isEqualTo("ssh://git@git.example.com:2222/team/demo.git");
        // .git 是平台自己的管件，不进导出清单；路径归一是上层的事，这里交原样相对路径。
        assertThat(export.files()).extracting(f -> f.path()).containsExactly("package.json");
    }

    @Test
    void preflightFailureIsThrownInsteadOfReturnedAsAReport() {
        when(resolver.preflight(any())).thenReturn(new GitPreflightResult(false,
                GitPreflightResult.Checks.none(), null, GitTransport.SSH_KEY, "PLUGIN_GIT_UNREACHABLE"));

        assertThatThrownBy(() -> exporter().export("https://git.example.com/team/demo"))
                .isInstanceOf(LocalizedDomainException.class)
                .extracting("errorCode").isEqualTo("PLUGIN_GIT_UNREACHABLE");
    }

    private void stubTree(Map<String, String> files) throws Exception {
        when(resolver.preflight(any())).thenReturn(GitPreflightResult.success(
                new GitPreflightResult.Checks(true, true, true, true, true, true, true, true),
                new GitResolvedRef("main", "a".repeat(40), java.time.Instant.parse("2026-12-09T00:00:00Z"))));
        doAnswer(invocation -> {
            Path target = invocation.getArgument(2);
            for (Map.Entry<String, String> file : files.entrySet()) {
                Path path = target.resolve(file.getKey());
                Files.createDirectories(path.getParent());
                Files.writeString(path, file.getValue(), StandardCharsets.UTF_8);
            }
            return target;
        }).when(resolver).exportTree(any(), any(), any(), any(Duration.class));
    }
}
