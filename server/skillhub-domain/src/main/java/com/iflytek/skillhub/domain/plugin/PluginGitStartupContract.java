package com.iflytek.skillhub.domain.plugin;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Fail-closed startup contract for the Git source (tasks.md T01 regression 7,
 * activation: T14, design §11.1 / §16 item 7).
 *
 * <p>v1 ships SSH only. This pure validator is available before T14 so the
 * guardrail is executable today; T14 wires it into application startup and
 * {@code SshKeyGitResolver}. There is deliberately no switch equivalent to
 * {@code StrictHostKeyChecking=no}.
 */
public final class PluginGitStartupContract {

    public static final String TRANSPORT_ENV = "SKILLHUB_PLUGIN_GIT_TRANSPORT";
    public static final String KNOWN_HOSTS_ENV = "SKILLHUB_PLUGIN_GIT_KNOWN_HOSTS";
    public static final String HOST_KEY_PINS_ENV = "SKILLHUB_PLUGIN_GIT_HOST_KEY_PINS";
    public static final String SSH_KEY_PATH_ENV = "SKILLHUB_PLUGIN_GIT_SSH_KEY_PATH";
    public static final String DEFAULT_TRANSPORT = "ssh";

    /** Five failure classes that must abort startup rather than silently fall back. */
    public static final List<String> FAILURE_SCENARIOS = List.of(
            "transport https is not implemented",
            "missing both host key pin sources",
            "missing ssh private key",
            "conflicting host key pin sources",
            "no strict-host-key-checking bypass switch");

    private PluginGitStartupContract() {
    }

    /**
     * Validates the Git startup environment.
     *
     * @param environment effective configuration values keyed by environment variable name
     * @throws IllegalStateException when a fail-closed condition is present
     */
    public static void validate(Map<String, String> environment) {
        String transport = environment.getOrDefault(TRANSPORT_ENV, DEFAULT_TRANSPORT);
        if (!DEFAULT_TRANSPORT.equalsIgnoreCase(transport)) {
            throw new IllegalStateException("plugin.git.transport." + transport + " is not implemented in this release");
        }

        boolean hasKnownHosts = hasText(environment.get(KNOWN_HOSTS_ENV));
        boolean hasPins = hasText(environment.get(HOST_KEY_PINS_ENV));
        if (!hasKnownHosts && !hasPins) {
            throw new IllegalStateException("plugin.git.hostKeyPin.missing: configure exactly one pin source");
        }
        if (hasKnownHosts && hasPins) {
            throw new IllegalStateException("plugin.git.hostKeyPin.conflict: configure exactly one pin source");
        }
        if (!hasText(environment.get(SSH_KEY_PATH_ENV))) {
            throw new IllegalStateException("plugin.git.sshKey.missing: deploy key path is required");
        }

        for (Map.Entry<String, String> entry : environment.entrySet()) {
            String value = entry.getValue() == null ? "" : entry.getValue();
            if (value.toUpperCase(Locale.ROOT).contains("STRICTHOSTKEYCHECKING=NO")
                    || value.toUpperCase(Locale.ROOT).contains("STRICT_HOST_KEY_CHECKING=NO")) {
                throw new IllegalStateException("plugin.git.hostKeyCheck.bypassNotSupported: " + entry.getKey());
            }
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
