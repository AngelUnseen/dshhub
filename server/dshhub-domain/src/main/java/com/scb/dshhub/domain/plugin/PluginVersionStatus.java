package com.scb.dshhub.domain.plugin;

/** 技能侧八个共同状态，加上插件内部代发的两个状态。 */
public enum PluginVersionStatus {
    DRAFT,
    SCANNING,
    SCAN_FAILED,
    UPLOADED,
    PENDING_REVIEW,
    PUBLISHING,
    PUBLISH_FAILED,
    PUBLISHED,
    REJECTED,
    YANKED
}
