package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.scb.dshhub.domain.plugin.source.GitErrors;
import java.util.Locale;

/**
 * JGit 传输异常 → 五类稳定 Git 错误码（design §7.4 C 族）。
 *
 * <p>不许笼统报"拉取失败"：预检失败要逐类可辨。JGit 的异常 message 是英文且不保证稳定，
 * 因此这里只在内部做分类，用户可见文案一律来自 i18n key。
 */
public final class GitErrorClassifier {

    private GitErrorClassifier() {
    }

    /** 把任意 JGit / SSH 异常翻译为结构化 LocalizedDomainException。 */
    public static LocalizedDomainException classify(Throwable error, String host, String repoPath) {
        String message = collectMessages(error).toLowerCase(Locale.ROOT);
        if (message.contains("hostkey") || message.contains("host key")
                || message.contains("server key verification") || message.contains("knownhosts")) {
            return GitErrors.authFailed(host);
        }
        if (message.contains("auth fail") || message.contains("permission denied")
                || message.contains("publickey") || message.contains("authentication")
                || message.contains("401") || message.contains("403")) {
            return GitErrors.authFailed(host);
        }
        if (message.contains("not found") || message.contains("does not appear to be a git repository")
                || message.contains("repository not found") || message.contains("no such repository")) {
            return GitErrors.repoNotFound(repoPath);
        }
        if (message.contains("unreachable") || message.contains("could not resolve host")
                || message.contains("connection refused") || message.contains("timed out")
                || message.contains("timeout") || message.contains("connection reset")) {
            return GitErrors.unreachable(host, "transport");
        }
        // 未知传输异常按"不可达"处理：它一定不是"仓库不存在"或"认证成功"，fail closed。
        return GitErrors.unreachable(host, "transport");
    }

    /** 默认分支缺失是显式检查结果，不走异常分类。 */
    public static LocalizedDomainException defaultBranchMissing(String repoPath) {
        return GitErrors.defaultBranchMissing(repoPath);
    }

    private static String collectMessages(Throwable error) {
        StringBuilder builder = new StringBuilder();
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 8) {
            if (current.getMessage() != null) {
                builder.append(current.getMessage()).append(' ');
            }
            builder.append(current.getClass().getSimpleName()).append(' ');
            current = current.getCause();
        }
        return builder.toString();
    }
}
