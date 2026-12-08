package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitErrors;
import com.scb.dshhub.domain.plugin.source.GitPreflightResult;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.eclipse.jgit.api.CloneCommand;
import org.mockito.Answers;
import org.eclipse.jgit.lib.Ref;
import org.junit.jupiter.api.Test;

/** 浅克隆参数与预检不克隆的断言（design §3.4.1）。 */
class SshKeyGitResolverTest {

    private static GitSourceConfig config() {
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put(GitSourceConfig.PREFIX + "allowed-hosts", "git.corp");
        properties.put(GitSourceConfig.PREFIX + "url-templates", "git.corp=ssh://git@git.corp:2222/{path}");
        return GitSourceConfig.from(properties);
    }

    private static GitCloneUrl url() {
        return GitCloneUrl.parse("git@git.corp:team/dsh-plugin.git", config());
    }

    private static GitResolvedRef ref() {
        return new GitResolvedRef("refs/heads/main", "a".repeat(40), Instant.parse("2026-12-02T00:00:00Z"));
    }

    @Test
    void cloneCommandIsAlwaysDepthOneSingleBranchWithoutTags() {
        SshKeyGitResolver resolver = new SshKeyGitResolver(config(), SshHostKeyPinner.rejectAll(),
                Clock.systemUTC());
        CloneCommand command = mock(CloneCommand.class, Answers.RETURNS_SELF);
        resolver.configureClone(command, ref(), 60_000);
        verify(command).setBranch("refs/heads/main");
        verify(command).setCloneAllBranches(false);
        verify(command).setNoTags();
        verify(command).setDepth(1);
        verify(command).setTimeout(60_000);
        verify(command).setTransportConfigCallback(any());
    }

    @Test
    void preflightUsesOnlyLsRemoteAndNeverExportsTheTree() {
        SshKeyGitResolver resolver = new SshKeyGitResolver(config(), SshHostKeyPinner.rejectAll(),
                Clock.systemUTC()) {
            @Override
            Map<String, Ref> listRefs(GitCloneUrl requested) {
                return Map.of();
            }

            @Override
            void assertDnsSafe(GitCloneUrl requested) {
                // 离线夹具：跳过真实 DNS 解析，握手与分支解析仍走被测代码。
            }

            @Override
            public Path exportTree(GitCloneUrl requested, GitResolvedRef resolved, Path target,
                                   java.time.Duration budget) {
                throw new AssertionError("preflight must not clone");
            }
        };
        GitPreflightResult result = resolver.preflight(url());
        assertEquals(false, result.ok());
        assertEquals(GitErrors.DEFAULT_BRANCH_MISSING, result.errorCode());
    }

    @Test
    void disabledSourceFailsClosedBeforeAnyNetworkCall() {
        SshKeyGitResolver resolver = new SshKeyGitResolver(GitSourceConfig.disabled(),
                SshHostKeyPinner.rejectAll(), Clock.systemUTC());
        LocalizedDomainException error = assertThrows(LocalizedDomainException.class, () -> resolver.resolve(url()));
        assertEquals(GitErrors.UNREACHABLE, error.errorCode());
    }
}
