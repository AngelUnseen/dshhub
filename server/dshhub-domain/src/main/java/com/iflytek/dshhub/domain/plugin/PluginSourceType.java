package com.iflytek.dshhub.domain.plugin;

/**
 * 插件制品的分发来源。受 {@code ck_plugin_version_source} 约束，库里存小写文本；
 * 反向解析只接受这两个值。
 */
public enum PluginSourceType {
    NPM("npm"),
    GIT("git");

    private final String dbValue;

    PluginSourceType(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

        /** 严格反向映射；未知值直接拒绝，绝不猜一个默认值。 */
    public static PluginSourceType fromDbValue(String value) {
        for (PluginSourceType candidate : values()) {
            if (candidate.dbValue.equals(value)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("unknown plugin source type: " + value);
    }
}
