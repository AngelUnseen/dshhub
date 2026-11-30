package com.iflytek.dshhub.domain.plugin;

/**
 * 七个版本状态，由 design §5.2 固定。{@code PUBLISHED}、{@code revoke_*} 与任何
 * {@code LISTED_DIRECT} 变体都刻意不存在，不要为 npm/git 直上再造新状态名。
 */
public enum PluginVersionStatus {
    SCAN_PASSED,
    REVIEW_PENDING,
    APPROVED,
    PUBLISHING,
    LISTED,
    REJECTED,
    YANKED
}
