package com.scb.dshhub.domain.plugin;

/**
 * 异步提交生命周期；每个终态都会让派发谓词停止命中。
 *
 * <p>提交单与版本是两个不同的东西：扫描开始前版本行还不存在，所以 {@code SCANNING} /
 * {@code SCAN_RED} / {@code SCAN_FAILED} 只在这里出现。取值命名与 {@link PluginVersionStatus}
 * 保持一致（{@code PENDING_REVIEW} 而非 {@code REVIEW_PENDING}，{@code PUBLISHED} 而非
 * {@code LISTED}），否则两个枚举在同一段代码里同名不同义，搜索时无法区分。
 */
public enum PluginSubmitStatus {
    RECEIVED,
    MATERIALIZING,
    SCANNING,
    SCAN_RED,
    PENDING_REVIEW,
    PUBLISHING,
    PUBLISHED,
    SCAN_FAILED,
    REVIEW_REJECTED,
    PUBLISH_FAILED,
    VALIDATION_FAILED,
    CANCELED;

    /** 该状态是否参与 {@code uq_plugin_submission_active} 的“同版本在途唯一”约束。 */
    public boolean isInFlight() {
        return this == RECEIVED
                || this == MATERIALIZING
                || this == SCANNING
                || this == PENDING_REVIEW
                || this == PUBLISHING;
    }

    /** 该状态是否为终态（worker 不再继续迁移）。 */
    public boolean isTerminal() {
        return this == PUBLISHED
                || this == SCAN_FAILED
                || this == REVIEW_REJECTED
                || this == PUBLISH_FAILED
                || this == VALIDATION_FAILED
                || this == CANCELED;
    }
}
