package com.iflytek.dshhub.domain.plugin;

/**
 * 内部提交渠道，记录在 {@code plugin_submission.source} 与
 * {@code plugin_version.submission_source}；属于内部术语，绝不出现在用户可见文案里。
 */
public enum PluginSubmissionSource {
    NPM("npm"),
    GIT("git"),
    ZIP("zip"),
    FOLDER("folder");

    private final String dbValue;

    PluginSubmissionSource(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

        /** 严格反向映射；未知值直接拒绝，绝不猜一个默认值。 */
    public static PluginSubmissionSource fromDbValue(String value) {
        for (PluginSubmissionSource candidate : values()) {
            if (candidate.dbValue.equals(value)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("unknown plugin submission source: " + value);
    }

        /** 只有 zip/folder 上传型来源需要平台发布规范化后的包；npm/git 直接上架。 */
    public boolean requiresPublication() {
        return this == ZIP || this == FOLDER;
    }
}
