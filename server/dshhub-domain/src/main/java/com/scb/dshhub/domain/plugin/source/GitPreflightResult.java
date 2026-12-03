package com.scb.dshhub.domain.plugin.source;

/**
 * Git 预检报告（design §7.2 / backend/10）。
 *
 * <p>{@code ok=false} 也是正常的 200 响应：这是"检查报告"而不是"操作失败"。
 * 五类失败逐类给出 errorCode，前端按冻结映射取不同文案，绝不笼统报"拉取失败"。
 * 预检只做 ls-remote 级别检查，<b>不克隆、不读任何文件</b>。
 */
public record GitPreflightResult(boolean ok,
                                 Checks checks,
                                 GitResolvedRef resolved,
                                 GitTransport transport,
                                 String errorCode) {

    public record Checks(boolean urlParsed,
                         boolean hostAllowed,
                         boolean dnsSafe,
                         boolean handshakeOk,
                         boolean hostKeyVerified,
                         boolean authOk,
                         boolean repoExists,
                         boolean defaultBranchFound) {

        public static Checks none() {
            return new Checks(false, false, false, false, false, false, false, false);
        }
    }

    public static GitPreflightResult success(Checks checks, GitResolvedRef resolved) {
        return new GitPreflightResult(true, checks, resolved, GitTransport.SSH_KEY, null);
    }

    public static GitPreflightResult failure(Checks checks, String errorCode) {
        return new GitPreflightResult(false, checks, null, GitTransport.SSH_KEY, errorCode);
    }
}
