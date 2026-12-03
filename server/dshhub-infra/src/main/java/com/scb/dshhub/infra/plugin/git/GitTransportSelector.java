package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.GitSourceResolver;
import com.scb.dshhub.domain.plugin.source.GitTransport;
import com.scb.dshhub.domain.plugin.source.PluginGitStartupContract;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 启动时唯一的 Git 传输装配点（design §3.4.1 / §16 回归保护 7）。
 *
 * <p>两条路不能同时存在：HTTPS 配置一律启动失败并提示"本期未实现"，不静默回退 SSH。
 * Git 来源开启（host 白名单非空）时，host key pin 与私钥必须齐备，且不存在任何等价于
 * {@code StrictHostKeyChecking=no} 的跳过开关。
 */
public final class GitTransportSelector {

    public static final String HTTPS_NOT_IMPLEMENTED = "plugin.git.transport.https is not implemented in this release";

    private GitTransportSelector() {
    }

    /**
     * @throws IllegalStateException 命中任一 fail-closed 条件时终止启动
     */
    public static GitSourceResolver select(GitSourceConfig config,
                                           SshKeyGitResolver sshResolver,
                                           HttpsTokenGitResolver httpsResolver) {
        if (config == null) {
            throw new IllegalStateException("plugin.git.config.missing");
        }
        GitTransport transport = config.transportType();
        if (transport == GitTransport.HTTPS_TOKEN) {
            // 即使 Git 来源未启用也不静默降级：显式配错必须当场失败。
            throw new IllegalStateException(HTTPS_NOT_IMPLEMENTED);
        }
        if (!config.gitEnabled()) {
            // 白名单空 = Git 来源下线（fail closed），不需要私钥/host key；返回只会拒绝调用的解析器。
            return sshResolver;
        }
        PluginGitStartupContract.validate(config.startupEnvironment());
        requireReadableKey(config.sshKeyPath(), PluginGitStartupContract.SSH_KEY_PATH_ENV);
        if (!config.knownHosts().isBlank()) {
            requireReadableKey(config.knownHosts(), PluginGitStartupContract.KNOWN_HOSTS_ENV);
        }
        // 提前构造 pin：解析失败也要在启动期暴露，不能等到第一个请求才失败。
        SshHostKeyPinner.create(config);
        return sshResolver;
    }

    private static void requireReadableKey(String path, String label) {
        if (path == null || path.isBlank()) {
            throw new IllegalStateException("plugin.git." + label + ".missing: " + label + " is required");
        }
        Path candidate = Path.of(path);
        if (!Files.isRegularFile(candidate) || !Files.isReadable(candidate)) {
            throw new IllegalStateException("plugin.git." + label + ".missing: unreadable " + label);
        }
    }
}
