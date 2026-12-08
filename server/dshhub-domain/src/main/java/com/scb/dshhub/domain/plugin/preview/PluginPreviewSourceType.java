package com.scb.dshhub.domain.plugin.preview;

/**
 * 预检来源类型，记录在 {@code plugin_preview.source_type}。
 *
 * <p>只有两种取值：预检是「拿一个制品出来」的动作，{@code folder} 在 multipart 上
 * 与 {@code zip} 完全同形（浏览器只会发压缩包），所以受理侧统一按 {@code zip} 记录，
 * 与 {@code plugin_version.submission_source} 的四种取值不是同一个维度。
 */
public enum PluginPreviewSourceType {
    ZIP("zip"),
    GIT("git");

    private final String dbValue;

    PluginPreviewSourceType(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    /** 严格反向映射；未知值直接拒绝，绝不猜一个默认值。 */
    public static PluginPreviewSourceType fromDbValue(String value) {
        for (PluginPreviewSourceType candidate : values()) {
            if (candidate.dbValue.equals(value)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("unknown plugin preview source type: " + value);
    }
}
