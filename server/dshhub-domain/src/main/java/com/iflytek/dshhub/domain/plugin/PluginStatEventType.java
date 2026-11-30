package com.iflytek.dshhub.domain.plugin;

/**
 * v1 只保留两个事件；“下载量”与“仅收录”已删除，因为站内无法确认 DSH 侧是否安装成功。
 */
public enum PluginStatEventType {
    VIEW("view"),
    COPY_PROMPT("copy_prompt");

    private final String dbValue;

    PluginStatEventType(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

        /** 严格反向映射；未知值直接拒绝，绝不猜一个默认值。 */
    public static PluginStatEventType fromDbValue(String value) {
        for (PluginStatEventType candidate : values()) {
            if (candidate.dbValue.equals(value)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("unknown plugin stat event: " + value);
    }
}
