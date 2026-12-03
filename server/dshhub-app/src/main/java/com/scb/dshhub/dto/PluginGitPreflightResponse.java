package com.scb.dshhub.dto;

import com.scb.dshhub.domain.plugin.source.GitPreflightResult;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code POST /api/v1/plugins/git/preflight} 的 200 载荷（design backend/10）。
 *
 * <p>这是"检查报告"而不是"操作失败"：{@code ok=false} 仍旧 200，
 * 五类失败以稳定 {@code errorCode} 区分，前端按唯一错误码映射取不同文案。
 */
public record PluginGitPreflightResponse(boolean ok,
                                         Map<String, Boolean> checks,
                                         Resolved resolved,
                                         String transport,
                                         String errorCode) {

    public record Resolved(String defaultBranch, String headCommit) {
    }

    public static PluginGitPreflightResponse from(GitPreflightResult result) {
        GitPreflightResult.Checks source = result.checks();
        Map<String, Boolean> checks = new LinkedHashMap<>();
        checks.put("urlParsed", source.urlParsed());
        checks.put("hostAllowed", source.hostAllowed());
        checks.put("dnsSafe", source.dnsSafe());
        checks.put("handshakeOk", source.handshakeOk());
        checks.put("hostKeyVerified", source.hostKeyVerified());
        checks.put("authOk", source.authOk());
        checks.put("repoExists", source.repoExists());
        checks.put("defaultBranchFound", source.defaultBranchFound());
        GitResolvedRef ref = result.resolved();
        return new PluginGitPreflightResponse(result.ok(), checks,
                ref == null ? null : new Resolved(ref.branch(), ref.commit()),
                result.transport().wireValue(), result.errorCode());
    }
}
