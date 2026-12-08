package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.scb.dshhub.domain.plugin.source.GitErrors;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 预检五类错误逐类可辨，绝不笼统报"拉取失败"（design §7.4 C 族）。 */
class GitErrorClassifierTest {

    @TempDir
    Path tempDir;

    @Test
    void hostKeyFailureIsAuthFailed() {
        assertEquals(GitErrors.AUTH_FAILED, GitErrorClassifier.classify(
                new RuntimeException("HostKeyMismatchException"), "git.corp", "/team/repo.git").errorCode());
    }

    @Test
    void permissionDeniedIsAuthFailed() {
        assertEquals(GitErrors.AUTH_FAILED, GitErrorClassifier.classify(
                new RuntimeException("Auth fail for user git"), "git.corp", "/team/repo.git").errorCode());
    }

    @Test
    void missingRepositoryIsRepoNotFound() {
        assertEquals(GitErrors.REPO_NOT_FOUND, GitErrorClassifier.classify(
                new RuntimeException("repository not found"), "git.corp", "/team/repo.git").errorCode());
    }

    @Test
    void connectionFailureIsUnreachable() {
        assertEquals(GitErrors.UNREACHABLE, GitErrorClassifier.classify(
                new RuntimeException("Connection refused"), "git.corp", "/team/repo.git").errorCode());
    }

    @Test
    void defaultBranchMissingHasDedicatedCode() {
        assertEquals(GitErrors.DEFAULT_BRANCH_MISSING,
                GitErrorClassifier.defaultBranchMissing("/team/repo.git").errorCode());
    }

    @Test
    void packageNotFoundKeepsTheFixedWording() {
        LocalizedDomainException error = GitErrors.packageNotFound("a".repeat(40));
        assertEquals(GitErrors.PACKAGE_NOT_FOUND, error.errorCode());
        assertTrue(GitErrors.PACKAGE_NOT_FOUND_MESSAGE.contains("一个插件一个仓库"));
        // guidance 已由前端单一持有，服务端不再下发该字段
        assertFalse(error.details().containsKey("guidance"));
        assertFalse(GitErrors.PACKAGE_NOT_FOUND_MESSAGE.contains("path"));
    }

    @Test
    void knownHostsAndPinsAreMutuallyExclusive() throws IOException {
        Path key = tempDir.resolve("key");
        Path knownHosts = tempDir.resolve("known_hosts");
        Files.writeString(key, "private");
        Files.writeString(knownHosts, "git.corp ssh-ed25519 AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\n");
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put(GitSourceConfig.PREFIX + "allowed-hosts", "git.corp");
        properties.put(GitSourceConfig.PREFIX + "ssh-key-path", key.toString());
        properties.put(GitSourceConfig.PREFIX + "known-hosts", knownHosts.toString());
        GitSourceConfig config = GitSourceConfig.from(properties);
        assertTrue(SshHostKeyPinner.create(config).hasPinFor("git.corp", 22));
        assertTrue(SshHostKeyPinner.rejectAll().fingerprintsSizeForTest() == 0);
        assertThrows(IllegalStateException.class, () -> SshHostKeyPinner.create(
                new GitSourceConfig(config.transport(), config.allowedHosts(), config.allowedPathPrefixes(),
                        config.urlTemplates(), config.sshUser(), config.sshKeyPath(), config.sshKeyPathNext(),
                        config.knownHosts(), "git.corp=ssh-ed25519 AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")));
    }
}
