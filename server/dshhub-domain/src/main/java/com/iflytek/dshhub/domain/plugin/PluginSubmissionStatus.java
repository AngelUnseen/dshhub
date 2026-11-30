package com.iflytek.dshhub.domain.plugin;

/** 异步提交生命周期；每个终态都会让派发谓词停止命中。 */
public enum PluginSubmissionStatus {
    RECEIVED,
    MATERIALIZING,
    SCANNING,
    SCAN_RED,
    REVIEW_PENDING,
    PUBLISHING,
    LISTED,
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
                || this == REVIEW_PENDING
                || this == PUBLISHING;
    }

        /** 该状态是否为终态（worker 不再继续迁移）。 */
    public boolean isTerminal() {
        return this == LISTED
                || this == SCAN_FAILED
                || this == REVIEW_REJECTED
                || this == PUBLISH_FAILED
                || this == VALIDATION_FAILED
                || this == CANCELED;
    }
}
