package com.scb.dshhub.infra.plugin.git;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Git 传输契约（design §3.4 / §3.4.1）——**infra 内部形状，不出本包**。
 *
 * <p>它带 {@code Path} 与 {@code Duration}，是"把代码落到磁盘"这一步的接口，只有
 * {@link GitRepositoryExporter} 使用；上层看到的是 {@link GitRepositorySource}（check + export）。
 * domain 完全不参与 git：这里既不是领域端口，也没有领域实现。
 *
 * <p>v1 只装配 {@code SshKeyGitResolver}；HTTPS_TOKEN 实现只留形状、不进交付范围。
 * JGit / MINA sshd 一律留在 infra。
 */
public interface GitSourceResolver {

    /** 当前装配的传输方式；v1 恒为 SSH_KEY。 */
    GitTransport transport();

    /** {@code ls-remote}：解析默认分支及其 HEAD commit，不克隆。 */
    GitResolvedRef resolve(GitCloneUrl url);

    /**
     * {@code depth=1} 单分支浅克隆，导出到 {@code target} 并返回仓库根目录。
     * 禁子模块与符号链接， obey {@code budget}。
     */
    Path exportTree(GitCloneUrl url, GitResolvedRef ref, Path target, Duration budget);

    /** ls-remote 级别的检查报告，不克隆、不读文件。 */
    GitPreflightResult preflight(GitCloneUrl url);
}
