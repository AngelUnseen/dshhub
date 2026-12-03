package com.scb.dshhub.domain.plugin.source;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Git 来源出站端口（design §3.4 / §3.4.1）。
 *
 * <p>v1 只装配 {@code SshKeyGitResolver}；HTTPS_TOKEN 实现只留端口形状、不进交付范围。
 * domain 只声明端口，JGit / MINA sshd 一律留在 infra。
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
