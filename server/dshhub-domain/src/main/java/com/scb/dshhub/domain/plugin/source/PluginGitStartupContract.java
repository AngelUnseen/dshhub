package com.scb.dshhub.domain.plugin.source;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Git 来源的 fail-closed 启动契约（tasks.md T01 回归保护 7，激活任务 T14，design §11.1 / §16 第 7 条）。
 *
 * <p>v1 只交付 SSH。这个纯校验器在 T14 之前即可运行，让守卫今天就是可执行的；T14 再把它接入
 * 应用启动与 {@code SshKeyGitResolver}。刻意不提供任何等价于 {@code StrictHostKeyChecking=no}
 * 的开关：缺配置必须启动失败，不能静默放行。
 */
public final class PluginGitStartupContract {

    public static final String TRANSPORT_ENV = "DSHHUB_PLUGIN_GIT_TRANSPORT";
    public static final String KNOWN_HOSTS_ENV = "DSHHUB_PLUGIN_GIT_KNOWN_HOSTS";
    public static final String HOST_KEY_PINS_ENV = "DSHHUB_PLUGIN_GIT_HOST_KEY_PINS";
    public static final String SSH_KEY_PATH_ENV = "DSHHUB_PLUGIN_GIT_SSH_KEY_PATH";
    public static final String DEFAULT_TRANSPORT = "ssh";

        /** 五类必须终止启动的失败条件；任何一类都不允许静默回退。 */
    public static final List<String> FAILURE_SCENARIOS = List.of(
            "transport https is not implemented",
            "missing both host key pin sources",
            "missing ssh private key",
            "conflicting host key pin sources",
            "no strict-host-key-checking bypass switch");

    private PluginGitStartupContract() {
    }

        /**
         * 校验 Git 启动环境。
         *
         * @param environment 以环境变量名为键的最终生效配置
         * @throws IllegalStateException 命中任一 fail-closed 条件时抛出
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
