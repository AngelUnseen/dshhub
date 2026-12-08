package com.scb.dshhub.domain.plugin.submit;

/**
 * 内部提交渠道，记录在 {@code plugin_version.submission_source} 与
 * {@code plugin_version.submission_source}；属于内部术语，绝不出现在用户可见文案里。
 */
public enum PluginSubmitSource {
    NPM("npm"),
    GIT("git"),
    ZIP("zip"),
    FOLDER("folder");

    private final String dbValue;

    PluginSubmitSource(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

        /** 严格反向映射；未知值直接拒绝，绝不猜一个默认值。 */
    public static PluginSubmitSource fromDbValue(String value) {
        for (PluginSubmitSource candidate : values()) {
            if (candidate.dbValue.equals(value)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("unknown plugin submission source: " + value);
    }

    /**
     * 只有 npm 来源不需要平台代发：包本来就在源上。
     *
     * <p>zip / folder 上传物需要规范化后发布；<b>git 也需要</b>——索引只出现
     * {@code source.type = "npm"}，客户端不接触任何 git 凭据（SSH / https / insteadOf /
     * fetch 任意 sha 这些问题因此结构性消失），同时消除"同一个 {@code name@version}
     * 对应不同 commit"的不一致。
     */
    public boolean requiresPublication() {
        return this == ZIP || this == FOLDER || this == GIT;
    }
}
