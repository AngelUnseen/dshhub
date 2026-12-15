package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.plugin.validation.PluginPublishProperties;
import com.scb.dshhub.domain.shared.validation.PackageRawFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Git 仓库导出的唯一实现：解析地址 → 预检 → 浅克隆到临时目录 → 读出条目 → 清理。
 *
 * <p>这些步骤全部属于基础设施：临时目录、限时、文件系统遍历、传输选择都在这里收口，
 * 上层只看到 {@link GitRepositorySource.Export}。之前这段编排放在 app 的
 * {@code PluginGitPreviewSource} 里，等于让业务层负责磁盘与进程预算，是不对的。
 *
 * <p>克隆出来的 {@code .git} 由 {@link GitTreeReader} 在读之前整棵跳过——那是平台的管件，
 * 不是包内容；符号链接与子模块仍然整包拒绝。
 */
public class GitRepositoryExporter implements GitRepositorySource {

    /** 单次导出预算：clone 卡住时不能拖死请求线程。 */
    private static final Duration CLONE_BUDGET = Duration.ofSeconds(60);

    private final GitSourceResolver resolver;
    private final GitSourceConfig config;
    private final PluginPublishProperties limits;

    public GitRepositoryExporter(GitSourceResolver resolver, GitSourceConfig config, PluginPublishProperties limits) {
        this.resolver = Objects.requireNonNull(resolver);
        this.config = config == null ? GitSourceConfig.disabled() : config;
        this.limits = Objects.requireNonNull(limits);
    }

    @Override
    public GitPreflightResult check(String repositoryUrl) {
        return resolver.preflight(GitCloneUrl.parse(repositoryUrl, config));
    }

    @Override
    public Export export(String repositoryUrl) {
        GitCloneUrl url = GitCloneUrl.parse(repositoryUrl, config);
        GitPreflightResult preflight = resolver.preflight(url);
        if (!preflight.ok() || preflight.resolved() == null) {
            // 预检报告是"检查结果"，但导出是一次操作：失败必须抛出，不能把 ok=false 往上递。
            throw GitErrors.preflightFailed(preflight.errorCode(), url);
        }
        return readTree(url, preflight.resolved());
    }

    private Export readTree(GitCloneUrl url, GitResolvedRef ref) {
        Path root;
        try {
            root = Files.createTempDirectory("dshhub-git-export-");
        } catch (IOException e) {
            throw new IllegalStateException("failed to prepare the git export workspace", e);
        }
        try {
            Path tree = root.resolve("tree");
            resolver.exportTree(url, ref, tree, CLONE_BUDGET);
            List<PackageRawFile> files = GitTreeReader.read(tree, limits);
            return new Export(ref, url.canonicalUrl(), files);
        } finally {
            deleteQuietly(root);
        }
    }

    private static void deleteQuietly(Path root) {
        try (var paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录清理失败不影响导出结果；操作系统会回收。
                }
            });
        } catch (IOException ignored) {
            // 同上。
        }
    }
}
