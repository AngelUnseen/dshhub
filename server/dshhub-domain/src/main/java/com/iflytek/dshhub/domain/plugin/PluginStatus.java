package com.iflytek.dshhub.domain.plugin;

/** 插件生命周期状态，与 {@code plugin.status} 中的取值逐字一致。 */
public enum PluginStatus {
    DRAFT,
    PENDING,
    LISTED,
    HIDDEN,
    BLOCKED,
    REMOVED
}
