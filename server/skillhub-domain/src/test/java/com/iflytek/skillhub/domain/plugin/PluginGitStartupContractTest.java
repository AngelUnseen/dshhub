package com.iflytek.skillhub.domain.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Regression guard 7, activation task T14 (design §16 item 7).
 * Configuration-level startup assertions are executable now; T14 additionally
 * wires the same contract into Spring startup and SshKeyGitResolver assembly.
 */
class PluginGitStartupContractTest {

    private static Map<String, String> validEnvironment() {
        Map<String, String> environment = new HashMap<>();
        environment.put(PluginGitStartupContract.KNOWN_HOSTS_ENV, "/etc/git/known_hosts");
        environment.put(PluginGitStartupContract.SSH_KEY_PATH_ENV, "/run/secrets/git_deploy_key");
        return environment;
    }

    @Test
    void transportDefaultsToSshWithoutAnyExplicitConfiguration() {
        Map<String, String> environment = validEnvironment();
        assertDoesNotThrow(() -> PluginGitStartupContract.validate(environment));
        assertEquals("ssh", environment.getOrDefault(
                PluginGitStartupContract.TRANSPORT_ENV, PluginGitStartupContract.DEFAULT_TRANSPORT));
    }

    @Test
    void httpsTransportFailsStartupInsteadOfSilentlyFallingBack() {
        Map<String, String> environment = validEnvironment();
        environment.put(PluginGitStartupContract.TRANSPORT_ENV, "https");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> PluginGitStartupContract.validate(environment));
        assertTrue(error.getMessage().contains("not implemented"));
    }

    @Test
    void missingHostKeyPinFailsClosed() {
        Map<String, String> environment = validEnvironment();
        environment.remove(PluginGitStartupContract.KNOWN_HOSTS_ENV);
        assertThrows(IllegalStateException.class, () -> PluginGitStartupContract.validate(environment));
    }

    @Test
    void missingPrivateKeyFailsClosed() {
        Map<String, String> environment = validEnvironment();
        environment.remove(PluginGitStartupContract.SSH_KEY_PATH_ENV);
        assertThrows(IllegalStateException.class, () -> PluginGitStartupContract.validate(environment));
    }

    @Test
    void conflictingHostKeyPinsFailClosed() {
        Map<String, String> environment = validEnvironment();
        environment.put(PluginGitStartupContract.HOST_KEY_PINS_ENV, "git.example:22=ssh-ed25519 AAAA");
        assertThrows(IllegalStateException.class, () -> PluginGitStartupContract.validate(environment));
    }

    @Test
    void noStrictHostKeyCheckingBypassIsAccepted() {
        Map<String, String> environment = validEnvironment();
        environment.put("GIT_SSH_COMMAND", "ssh -o StrictHostKeyChecking=no");
        assertThrows(IllegalStateException.class, () -> PluginGitStartupContract.validate(environment));
        assertEquals(5, PluginGitStartupContract.FAILURE_SCENARIOS.size());
    }
}
