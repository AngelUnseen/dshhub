package com.scb.dshhub.domain.plugin.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 回归保护 7，激活任务 T14（design §16 第 7 条）。
 * 配置级启动断言现在即可执行；T14 再把同一契约接入 Spring 启动流程与 SshKeyGitResolver 组装。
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
