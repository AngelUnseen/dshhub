package com.iflytek.dshhub.domain.plugin;

/** 举报理由码；与技能举报只共用“理由码 → 文案”的映射，不共用表与服务。 */
public enum PluginReportReason {
    MISLEADING("misleading"),
    MALICIOUS("malicious"),
    LICENSE("license"),
    SPAM("spam"),
    OTHER("other");

    private final String dbValue;

    PluginReportReason(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

        /** 严格反向映射；未知值直接拒绝，绝不猜一个默认值。 */
    public static PluginReportReason fromDbValue(String value) {
        for (PluginReportReason candidate : values()) {
            if (candidate.dbValue.equals(value)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("unknown plugin report reason: " + value);
    }
}
