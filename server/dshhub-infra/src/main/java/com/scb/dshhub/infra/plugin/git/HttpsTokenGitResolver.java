package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitPreflightResult;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceResolver;
import com.scb.dshhub.domain.plugin.source.GitTransport;
import java.nio.file.Path;
import java.time.Duration;

/**
 * HTTPS + token 的端口占位（design §3.4.1）。
 *
 * <p><b>本期不交付、不装配、不测试</b>：只保留接口形状，将来要加就新写一个实现类，
 * 调用方与端口都不动。任何调用都直接失败，绝不像 SSH 那样静默回退。
 */
public final class HttpsTokenGitResolver implements GitSourceResolver {

    private static final String MESSAGE = "plugin.git.transport.https is not implemented in this release";

    @Override
    public GitTransport transport() {
        return GitTransport.HTTPS_TOKEN;
    }

    @Override
    public GitResolvedRef resolve(GitCloneUrl url) {
        throw new IllegalStateException(MESSAGE);
    }

    @Override
    public Path exportTree(GitCloneUrl url, GitResolvedRef ref, Path target, Duration budget) {
        throw new IllegalStateException(MESSAGE);
    }

    @Override
    public GitPreflightResult preflight(GitCloneUrl url) {
        throw new IllegalStateException(MESSAGE);
    }
}
