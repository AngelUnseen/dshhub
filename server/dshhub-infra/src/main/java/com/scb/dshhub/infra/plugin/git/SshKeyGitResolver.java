package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitErrors;
import com.scb.dshhub.domain.plugin.source.GitPreflightResult;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.GitSourceResolver;
import com.scb.dshhub.domain.plugin.source.GitTransport;
import java.io.File;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.eclipse.jgit.api.CloneCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.LsRemoteCommand;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.transport.SshSessionFactory;
import org.eclipse.jgit.transport.SshTransport;
import org.eclipse.jgit.transport.Transport;
import org.eclipse.jgit.transport.sshd.KeyCache;
import org.eclipse.jgit.transport.sshd.SshdSessionFactory;
import org.eclipse.jgit.transport.sshd.SshdSessionFactoryBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * v1 唯一的 Git 来源实现：平台服务账号 + 私钥 + 强制 host key pin（design §3.4.1）。
 *
 * <p>三条硬约束：
 * <ol>
 *   <li>用户不能指定 ref / SHA：一律解析默认分支 HEAD，{@code depth=1} 单分支浅克隆；</li>
 *   <li>URL 里不放凭据，只读私钥来自 secret 挂载；host key 必须命中 pin；</li>
 *   <li>预检只做 {@code ls-remote}，不克隆、不读任何文件。</li>
 * </ol>
 * 通过 {@code TransportConfigCallback} 注入会话工厂，不修改全局 {@code SshSessionFactory}。
 */
public class SshKeyGitResolver implements GitSourceResolver {

    private static final Logger log = LoggerFactory.getLogger(SshKeyGitResolver.class);
    private static final Duration LIST_REMOTE_BUDGET = Duration.ofSeconds(15);

    private final GitSourceConfig config;
    private final SshHostKeyPinner pinner;
    private final Clock clock;
    private final SshSessionFactory sessionFactory;

    public SshKeyGitResolver(GitSourceConfig config, SshHostKeyPinner pinner, Clock clock) {
        this.config = config == null ? GitSourceConfig.disabled() : config;
        this.pinner = pinner;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.sessionFactory = buildSessionFactory();
    }

    @Override
    public GitTransport transport() {
        return GitTransport.SSH_KEY;
    }

    @Override
    public GitResolvedRef resolve(GitCloneUrl url) {
        requireEnabled();
        assertDnsSafe(url);
        Map<String, Ref> refs = listRefs(url);
        return resolvedRef(url, refs);
    }

    @Override
    public Path exportTree(GitCloneUrl url, GitResolvedRef ref, Path target, Duration budget) {
        requireEnabled();
        if (url == null || ref == null || target == null) {
            throw new IllegalArgumentException("url, ref and target must not be null");
        }
        assertDnsSafe(url);
        int timeoutMillis = (int) Math.min(
                (budget == null ? Duration.ofSeconds(60) : budget).toMillis(), Integer.MAX_VALUE);
        try {
            CloneCommand command = configureClone(Git.cloneRepository()
                    .setURI(url.canonicalUrl())
                    .setDirectory(target.toFile()), ref, timeoutMillis);
            try (Git clone = command.call()) {
                ObjectId head = clone.getRepository().resolve("HEAD");
                String actual = head == null ? "" : head.name().toLowerCase(java.util.Locale.ROOT);
                if (!ref.commit().equals(actual)) {
                    throw GitErrors.commitUnresolved(ref.commit(), actual);
                }
            }
        } catch (com.scb.dshhub.domain.plugin.PluginApiException e) {
            throw e;
        } catch (Exception e) {
            throw GitErrorClassifier.classify(e, url.host(), url.path());
        }
        return target;
    }

    @Override
    public GitPreflightResult preflight(GitCloneUrl url) {
        GitPreflightResult.Checks checks = GitPreflightResult.Checks.none();
        if (url == null) {
            return GitPreflightResult.failure(checks, GitErrors.UNREACHABLE);
        }
        boolean urlParsed = true;
        boolean hostAllowed = config.isHostAllowed(url.host(), url.port(), url.path());
        checks = new GitPreflightResult.Checks(urlParsed, hostAllowed, false, false, false, false, false, false);
        if (!hostAllowed) {
            return GitPreflightResult.failure(checks, GitErrors.HOST_NOT_ALLOWED);
        }
        try {
            assertDnsSafe(url);
        } catch (com.scb.dshhub.domain.plugin.PluginApiException e) {
            return GitPreflightResult.failure(
                    with(checks, dnsSafe(false)),
                    GitErrors.HOST_NOT_ALLOWED.equals(e.errorCode())
                            ? GitErrors.HOST_NOT_ALLOWED : GitErrors.UNREACHABLE);
        }
        checks = with(checks, dnsSafe(true));
        Map<String, Ref> refs;
        try {
            // 唯一的握手点：ls-remote 会完成 SSH 握手、host key 校验与认证，但绝不克隆或读文件。
            refs = listRefs(url);
        } catch (com.scb.dshhub.domain.plugin.PluginApiException e) {
            return GitPreflightResult.failure(with(checks, handshakeOk(false)), e.errorCode());
        } catch (Exception e) {
            com.scb.dshhub.domain.plugin.PluginApiException classified =
                    GitErrorClassifier.classify(e, url.host(), url.path());
            return GitPreflightResult.failure(with(checks, handshakeOk(false)), classified.errorCode());
        }
        checks = with(checks, handshakeOk(true), hostKeyVerified(true), authOk(true), repoExists(true));
        try {
            GitResolvedRef resolved = resolvedRef(url, refs);
            checks = with(checks, defaultBranchFound(true));
            return GitPreflightResult.success(checks, resolved);
        } catch (com.scb.dshhub.domain.plugin.PluginApiException e) {
            return GitPreflightResult.failure(with(checks, defaultBranchFound(false)), e.errorCode());
        }
    }

    /**
     * ls-remote 的唯一调用点。刻意可见性为 package-private：测试可覆盖它来断言
     * "预检不克隆、不读文件"，无需真实内网 Git。
     */
    Map<String, Ref> listRefs(GitCloneUrl url) {
        try {
            LsRemoteCommand command = Git.lsRemoteRepository()
                    .setRemote(url.canonicalUrl())
                    .setHeads(false)
                    .setTags(false)
                    .setTimeout((int) LIST_REMOTE_BUDGET.toMillis())
                    .setTransportConfigCallback(this::configureTransport);
            return command.callAsMap();
        } catch (Exception e) {
            throw GitErrorClassifier.classify(e, url.host(), url.path());
        }
    }

    private GitResolvedRef resolvedRef(GitCloneUrl url, Map<String, Ref> refs) {
        Ref head = refs == null ? null : refs.get("HEAD");
        if (head == null) {
            throw GitErrors.defaultBranchMissing(url.path());
        }
        Ref target = head.isSymbolic() ? head.getTarget() : head;
        String branch = target == null ? null : target.getName();
        if (branch == null || !branch.startsWith("refs/heads/")) {
            throw GitErrors.defaultBranchMissing(url.path());
        }
        ObjectId commit = head.getObjectId();
        if (commit == null) {
            throw GitErrors.commitUnresolved("", "");
        }
        return new GitResolvedRef(branch, commit.name().toLowerCase(java.util.Locale.ROOT), clock.instant());
    }

    /** DNS 二次校验的可见 seam，便于离线单测覆盖握手与分支解析行为。 */
    void assertDnsSafe(GitCloneUrl url) {
        GitNetworkPolicy.assertDnsSafe(url);
    }

    /** 浅克隆参数的唯一定义点：测试可直接断言 depth=1 / 单分支 / 无 tag。 */
    CloneCommand configureClone(CloneCommand command, GitResolvedRef ref, int timeoutMillis) {
        return command
                .setBranch(ref.branch())
                .setCloneAllBranches(false)
                .setNoTags()
                .setDepth(1)
                .setTimeout(timeoutMillis)
                .setTransportConfigCallback(this::configureTransport);
    }

    private void configureTransport(Transport transport) {
        if (transport instanceof SshTransport sshTransport) {
            sshTransport.setSshSessionFactory(sessionFactory);
        }
    }

    private SshSessionFactory buildSessionFactory() {
        String home = System.getProperty("user.home", ".");
        return new SshdSessionFactoryBuilder()
                .setHomeDirectory(new File(home))
                .setSshDirectory(new File(home, ".ssh"))
                // 不读用户 ssh config、不读默认 known_hosts、不连 ssh-agent：身份只有一个，
                // 全部来自部署侧配置，避免"开发机上的 ~/.ssh 决定生产行为"。
                .setConfigFile(ignored -> null)
                .setDefaultKnownHostsFiles(ignored -> List.of())
                .setPreferredAuthentications("publickey")
                .setDefaultIdentities(ignored -> identityPaths())
                .setServerKeyDatabase((ignoredHome, ignoredSshDir) -> pinner)
                .build(new InMemoryKeyCache());
    }

    private List<Path> identityPaths() {
        List<Path> paths = new java.util.ArrayList<>();
        if (!config.sshKeyPath().isBlank()) {
            paths.add(Path.of(config.sshKeyPath()));
        }
        // 双钥轮换窗口：主钥失败时 JGit 会继续尝试第二把。
        if (!config.sshKeyPathNext().isBlank()) {
            paths.add(Path.of(config.sshKeyPathNext()));
        }
        return List.copyOf(paths);
    }

    private void requireEnabled() {
        if (!config.gitEnabled()) {
            throw com.scb.dshhub.domain.plugin.source.GitErrors.unreachable("", "disabled");
        }
    }

    private static GitPreflightResult.Checks with(GitPreflightResult.Checks base,
                                                  java.util.function.UnaryOperator<GitPreflightResult.Checks>... updates) {
        GitPreflightResult.Checks result = base;
        for (var update : updates) {
            result = update.apply(result);
        }
        return result;
    }

    private static java.util.function.UnaryOperator<GitPreflightResult.Checks> dnsSafe(boolean value) {
        return checks -> new GitPreflightResult.Checks(checks.urlParsed(), checks.hostAllowed(), value,
                checks.handshakeOk(), checks.hostKeyVerified(), checks.authOk(), checks.repoExists(),
                checks.defaultBranchFound());
    }

    private static java.util.function.UnaryOperator<GitPreflightResult.Checks> handshakeOk(boolean value) {
        return checks -> new GitPreflightResult.Checks(checks.urlParsed(), checks.hostAllowed(), checks.dnsSafe(),
                value, checks.hostKeyVerified(), checks.authOk(), checks.repoExists(), checks.defaultBranchFound());
    }

    private static java.util.function.UnaryOperator<GitPreflightResult.Checks> hostKeyVerified(boolean value) {
        return checks -> new GitPreflightResult.Checks(checks.urlParsed(), checks.hostAllowed(), checks.dnsSafe(),
                checks.handshakeOk(), value, checks.authOk(), checks.repoExists(), checks.defaultBranchFound());
    }

    private static java.util.function.UnaryOperator<GitPreflightResult.Checks> authOk(boolean value) {
        return checks -> new GitPreflightResult.Checks(checks.urlParsed(), checks.hostAllowed(), checks.dnsSafe(),
                checks.handshakeOk(), checks.hostKeyVerified(), value, checks.repoExists(), checks.defaultBranchFound());
    }

    private static java.util.function.UnaryOperator<GitPreflightResult.Checks> repoExists(boolean value) {
        return checks -> new GitPreflightResult.Checks(checks.urlParsed(), checks.hostAllowed(), checks.dnsSafe(),
                checks.handshakeOk(), checks.hostKeyVerified(), checks.authOk(), value, checks.defaultBranchFound());
    }

    private static java.util.function.UnaryOperator<GitPreflightResult.Checks> defaultBranchFound(boolean value) {
        return checks -> new GitPreflightResult.Checks(checks.urlParsed(), checks.hostAllowed(), checks.dnsSafe(),
                checks.handshakeOk(), checks.hostKeyVerified(), checks.authOk(), checks.repoExists(), value);
    }

    /** 进程内私钥缓存，避免每次 ls-remote 都重新读盘；关闭时清空。 */
    private static final class InMemoryKeyCache implements KeyCache {

        private final Map<Path, java.security.KeyPair> keys = new ConcurrentHashMap<>();

        @Override
        public java.security.KeyPair get(Path path, Function<? super Path, ? extends java.security.KeyPair> loader) {
            return keys.computeIfAbsent(path, loader);
        }

        @Override
        public void close() {
            keys.clear();
        }
    }
}
