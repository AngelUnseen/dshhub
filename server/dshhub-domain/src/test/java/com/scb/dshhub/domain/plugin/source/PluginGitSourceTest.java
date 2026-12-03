package com.scb.dshhub.domain.plugin.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.submit.PluginSubmissionPayload;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Git 地址归一、白名单与版本指纹契约（design §3.4.1 / §11.1）。 */
class PluginGitSourceTest {

    private static GitSourceConfig config() {
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put(GitSourceConfig.PREFIX + "transport", "ssh");
        properties.put(GitSourceConfig.PREFIX + "allowed-hosts", "git.corp,git.other:2222");
        properties.put(GitSourceConfig.PREFIX + "allowed-path-prefixes", "git.corp=/team/,/platform/");
        properties.put(GitSourceConfig.PREFIX + "url-templates",
                "git.corp=ssh://git@git.corp:2222/{path};git.other:2222=ssh://git@git.other:2222/{path}");
        properties.put(GitSourceConfig.PREFIX + "ssh-key-path", "/run/secrets/key");
        properties.put(GitSourceConfig.PREFIX + "known-hosts", "/etc/git/known_hosts");
        return GitSourceConfig.from(properties);
    }

    @Test
    void bothUrlFormsNormalizeToTheSameSshTemplate() {
        String expected = "ssh://git@git.corp:2222/team/dsh-plugin.git";
        assertEquals(expected, GitCloneUrl.parse("https://git.corp/team/dsh-plugin", config()).canonicalUrl());
        assertEquals(expected, GitCloneUrl.parse("git@git.corp:team/dsh-plugin.git", config()).canonicalUrl());
        GitCloneUrl parsed = GitCloneUrl.parse("git@git.corp:team/dsh-plugin.git", config());
        assertEquals("git.corp", parsed.host());
        assertEquals("team/dsh-plugin.git", parsed.path());
        assertEquals("ssh", parsed.scheme());
    }

    @Test
    void hostAndPathPrefixWhitelistFailClosed() {
        PluginApiException badHost = assertThrows(PluginApiException.class,
                () -> GitCloneUrl.parse("git@evil:team/dsh-plugin.git", config()));
        assertEquals(GitErrors.HOST_NOT_ALLOWED, badHost.errorCode());
        PluginApiException badPath = assertThrows(PluginApiException.class,
                () -> GitCloneUrl.parse("git@git.corp:private/dsh-plugin.git", config()));
        assertEquals(GitErrors.HOST_NOT_ALLOWED, badPath.errorCode());
        assertTrue(GitErrors.PACKAGE_NOT_FOUND_MESSAGE.contains("package.json"));
    }

    @Test
    void missingMappingIsRejectedInsteadOfGuessingProtocol() {
        GitSourceConfig noTemplate = new GitSourceConfig("ssh", List.of("git.corp"), Map.of(), Map.of(),
                "git", "/run/secrets/key", "", "/etc/git/known_hosts", "");
        PluginApiException error = assertThrows(PluginApiException.class,
                () -> GitCloneUrl.parse("https://git.corp/team/dsh-plugin", noTemplate));
        assertEquals(GitErrors.HOST_NOT_ALLOWED, error.errorCode());
    }

    @Test
    void disabledSourceRejectsEveryUrl() {
        PluginApiException error = assertThrows(PluginApiException.class,
                () -> GitCloneUrl.parse("git@git.corp:team/dsh-plugin.git", GitSourceConfig.disabled()));
        assertEquals(GitErrors.HOST_NOT_ALLOWED, error.errorCode());
        assertFalse(GitSourceConfig.disabled().gitEnabled());
    }

    @Test
    void gitFingerprintIsFrozenIntoPayload() {
        Map<String, Object> payload = PluginSubmissionPayload.git("ssh://git@git.corp:2222/team/dsh-plugin.git",
                PluginVisibility.PUBLIC);
        Instant resolvedAt = Instant.parse("2026-12-02T00:00:00Z");
        Map<String, Object> withRef = PluginSubmissionPayload.withGitRef(
                payload, "refs/heads/main", "a".repeat(40), resolvedAt);
        assertEquals("refs/heads/main", PluginSubmissionPayload.gitBranch(withRef).orElseThrow());
        assertEquals("a".repeat(40), PluginSubmissionPayload.gitCommit(withRef).orElseThrow());
        assertEquals(resolvedAt, PluginSubmissionPayload.gitResolvedAt(withRef).orElseThrow());
        assertEquals("ssh://git@git.corp:2222/team/dsh-plugin.git",
                PluginSubmissionPayload.repositoryUrl(withRef).orElseThrow());
    }
}
