package com.scb.dshhub.domain.plugin.source;

import java.time.Instant;

/**
 * 默认分支 HEAD 的解析结果（design §3.4.1）。
 *
 * <p>用户不能指定 ref / SHA；服务端只解析默认分支最新提交。
 * {@code commit} + {@code branch} + {@code resolvedAt} 三者一起构成版本指纹。
 */
public record GitResolvedRef(String branch, String commit, Instant resolvedAt) {

    private static final java.util.regex.Pattern COMMIT_ID =
            java.util.regex.Pattern.compile("^[0-9a-f]{40}$");

    public GitResolvedRef {
        if (branch == null || branch.isBlank()) {
            throw new IllegalArgumentException("branch must not be blank");
        }
        if (commit == null || !COMMIT_ID.matcher(commit).matches()) {
            throw new IllegalArgumentException("commit must be a 40-character lowercase hex id");
        }
        if (resolvedAt == null) {
            throw new IllegalArgumentException("resolvedAt must not be null");
        }
    }
}
