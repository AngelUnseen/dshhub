package com.scb.dshhub.infra.plugin.git;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.GitSourceResolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 回归保护 7：四类启动断言都必须 fail closed，且没有任何跳过开关（design §16 第 7 条）。 */
class GitTransportSelectorTest {

    @TempDir
    Path tempDir;

    private GitSourceConfig validConfig() throws IOException {
        Path key = tempDir.resolve("deploy_key");
        Path knownHosts = tempDir.resolve("known_hosts");
        Files.writeString(key, "PRIVATE KEY");
        Files.writeString(knownHosts, "git.corp ssh-ed25519 AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\n");
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put(GitSourceConfig.PREFIX + "transport", "ssh");
        properties.put(GitSourceConfig.PREFIX + "allowed-hosts", "git.corp");
        properties.put(GitSourceConfig.PREFIX + "ssh-key-path", key.toString());
        properties.put(GitSourceConfig.PREFIX + "known-hosts", knownHosts.toString());
        properties.put(GitSourceConfig.PREFIX + "url-templates", "git.corp=ssh://git@git.corp:2222/{path}");
        return GitSourceConfig.from(properties);
    }

    private GitSourceResolver select(GitSourceConfig config) {
        SshHostKeyPinner pinner = config.gitEnabled() && !config.knownHosts().isBlank()
                ? SshHostKeyPinner.create(config)
                : SshHostKeyPinner.rejectAll();
        SshKeyGitResolver ssh = new SshKeyGitResolver(config, pinner, java.time.Clock.systemUTC());
        return GitTransportSelector.select(config, ssh, new HttpsTokenGitResolver());
    }

    @Test
    void defaultTransportSelectsTheOnlySshImplementation() throws IOException {
        GitSourceConfig config = validConfig();
        assertInstanceOf(SshKeyGitResolver.class, select(config));
    }

    @Test
    void httpsTransportFailsStartupInsteadOfSilentlyFallingBack() throws IOException {
        GitSourceConfig config = withTransport(validConfig(), "https");
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> select(config));
        assertTrue(error.getMessage().contains("not implemented"), error.getMessage());
    }

    @Test
    void missingHostKeyPinFailsStartup() throws IOException {
        GitSourceConfig config = withoutPinSources(validConfig());
        assertThrows(IllegalStateException.class, () -> select(config));
    }

    @Test
    void missingPrivateKeyFailsStartup() throws IOException {
        GitSourceConfig original = validConfig();
        GitSourceConfig config = new GitSourceConfig(original.transport(), original.allowedHosts(),
                original.allowedPathPrefixes(), original.urlTemplates(), original.sshUser(),
                "", original.sshKeyPathNext(), original.knownHosts(), original.hostKeyPins());
        assertThrows(IllegalStateException.class, () -> select(config));
    }

    @Test
    void conflictingHostKeyPinsFailStartup() throws IOException {
        GitSourceConfig original = validConfig();
        GitSourceConfig config = new GitSourceConfig(original.transport(), original.allowedHosts(),
                original.allowedPathPrefixes(), original.urlTemplates(), original.sshUser(),
                original.sshKeyPath(), original.sshKeyPathNext(), original.knownHosts(),
                "git.corp=ssh-ed25519 AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
        assertThrows(IllegalStateException.class, () -> select(config));
    }

    @Test
    void noStrictHostKeyCheckingBypassSwitchIsAccepted() throws IOException {
        GitSourceConfig original = validConfig();
        Map<String, String> environment = new LinkedHashMap<>(original.startupEnvironment());
        environment.put("GIT_SSH_COMMAND", "ssh -o StrictHostKeyChecking=no");
        assertThrows(IllegalStateException.class,
                () -> com.scb.dshhub.domain.plugin.source.PluginGitStartupContract.validate(environment));
    }

    @Test
    void emptyHostWhitelistDisablesGitWithoutRequiringSecrets() {
        GitSourceConfig config = GitSourceConfig.disabled();
        assertDoesNotThrow(() -> select(config));
    }

    private static GitSourceConfig withTransport(GitSourceConfig source, String transport) {
        return new GitSourceConfig(transport, source.allowedHosts(), source.allowedPathPrefixes(),
                source.urlTemplates(), source.sshUser(), source.sshKeyPath(), source.sshKeyPathNext(),
                source.knownHosts(), source.hostKeyPins());
    }

    private static GitSourceConfig withoutPinSources(GitSourceConfig source) {
        return new GitSourceConfig(source.transport(), source.allowedHosts(), source.allowedPathPrefixes(),
                source.urlTemplates(), source.sshUser(), source.sshKeyPath(), source.sshKeyPathNext(),
                "", "");
    }
}
