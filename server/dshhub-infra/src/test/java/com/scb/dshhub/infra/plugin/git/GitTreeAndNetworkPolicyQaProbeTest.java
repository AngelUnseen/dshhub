package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitErrors;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * QA 独立探针（T14）：克隆树安全 + DNS 二次校验。
 *
 * <p>工程师没有任何 {@code GitTreeReader} / {@code GitNetworkPolicy} 测试；这里补上
 * "clone 后根目录只读打包" 与 "DNS rebinding 二次拦截" 的独立证据。
 */
class GitTreeAndNetworkPolicyQaProbeTest {

    @TempDir
    Path tempDir;

    private static final ArchiveLimits LIMITS = new ArchiveLimits(
            2000, 50L * 1024L * 1024L, 8L * 1024L, 512L * 1024L, 10, 8L * 1024L * 1024L);

    @Test
    void symlinkInsideTreeIsRejected() throws Exception {
        Path outside = tempDir.resolve("outside-secret.txt");
        Files.writeString(outside, "secret");
        Path tree = Files.createDirectory(tempDir.resolve("tree"));
        Files.writeString(tree.resolve("package.json"),
                "{\"name\":\"qa\",\"version\":\"1.0.0\",\"dsh\":{\"bundle\":\"index.js\"}}");
        try {
            Files.createSymbolicLink(tree.resolve("leak.txt"), outside);
        } catch (java.nio.file.FileSystemException | UnsupportedOperationException e) {
            // Windows 无管理员/开发者模式时无法创建符号链接，跳过而非误报；
            // 该平台的符号链接防护在 CI(Linux) 上由同一断言覆盖。
            org.junit.jupiter.api.Assumptions.assumeTrue(false,
                    "当前 OS 无创建符号链接权限，跳过：" + e.getClass().getSimpleName());
            return;
        }

        LocalizedDomainException error = assertThrows(LocalizedDomainException.class, () -> GitTreeReader.read(tree, LIMITS));
        assertEquals("PLUGIN_ARCHIVE_UNSAFE", error.errorCode());
        assertEquals("SYMLINK", error.details().get("reason"));
    }

    @Test
    void gitmodulesIsRejected() throws Exception {
        Path tree = Files.createDirectory(tempDir.resolve("tree-gitmodules"));
        Files.writeString(tree.resolve("package.json"), "{\"name\":\"qa\",\"version\":\"1.0.0\"}");
        Files.writeString(tree.resolve(".gitmodules"), "[submodule \"x\"]\n\tpath = x\n");

        LocalizedDomainException error = assertThrows(LocalizedDomainException.class, () -> GitTreeReader.read(tree, LIMITS));
        assertEquals("PLUGIN_ARCHIVE_UNSAFE", error.errorCode());
        assertEquals("SUBMODULE", error.details().get("reason"));
    }

    @Test
    void dotGitInternalsExcludedButRootPackageKept() throws Exception {
        Path tree = Files.createDirectory(tempDir.resolve("tree-clean"));
        Path gitDir = Files.createDirectory(tree.resolve(".git"));
        Files.writeString(gitDir.resolve("config"), "[core]\n");
        Files.writeString(tree.resolve("package.json"), "{\"name\":\"qa\",\"version\":\"1.0.0\"}");
        Files.writeString(tree.resolve("index.js"), "console.log(1)");

        List<PackageEntry> archive = GitTreeReader.read(tree, LIMITS);
        assertTrue(PackageEntries.find(archive, "package.json").isPresent());
        assertTrue(PackageEntries.find(archive, "index.js").isPresent());
        assertTrue(PackageEntries.find(archive, ".git/config").isEmpty(), ".git 内部文件不得进入包");
    }

    @Test
    void metadataAndLoopbackLiteralHostsAreRejected() {
        GitSourceConfig config = new GitSourceConfig("ssh",
                List.of("127.0.0.1", "169.254.169.254"), Map.of(),
                Map.of("127.0.0.1", "ssh://git@127.0.0.1/{path}",
                        "169.254.169.254", "ssh://git@169.254.169.254/{path}"),
                "git", "/k", "", "", "127.0.0.1=ssh-ed25519 AAAA");

        GitCloneUrl loopback = GitCloneUrl.parse("git@127.0.0.1:team/repo.git", config);
        LocalizedDomainException e1 = assertThrows(LocalizedDomainException.class, () -> GitNetworkPolicy.assertDnsSafe(loopback));
        assertEquals(GitErrors.HOST_NOT_ALLOWED, e1.errorCode(), "环回地址必须拒绝");

        GitCloneUrl metadata = GitCloneUrl.parse("git@169.254.169.254:team/repo.git", config);
        LocalizedDomainException e2 = assertThrows(LocalizedDomainException.class, () -> GitNetworkPolicy.assertDnsSafe(metadata));
        assertEquals(GitErrors.HOST_NOT_ALLOWED, e2.errorCode(), "云元数据地址必须拒绝");
    }
}
