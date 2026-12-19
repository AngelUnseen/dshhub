package com.scb.dshhub.domain.plugin.scan;

/**
 * 可信扫描裁决。按小写存储以匹配 {@code ck_plugin_*_verdict} 与 scanner 协议；
 * 它只是内部治理信号，绝不作为用户侧徽标展示（PRD v2.20 ②）。
 */
public enum PluginScanVerdict {
    CLEAR("clear"),
    REVIEW("review"),
    RED("red");

    private final String dbValue;

    PluginScanVerdict(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

        /** 严格反向映射；未知值直接拒绝，绝不猜一个默认值。 */
    public static PluginScanVerdict fromDbValue(String value) {
        for (PluginScanVerdict candidate : values()) {
            if (candidate.dbValue.equals(value)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("unknown plugin scan verdict: " + value);
    }

        /** red 裁决本身不是索引过滤失败，而是治理闸门；过滤与构建失败是两回事。 */
    public boolean blocksIndex() {
        return this == RED;
    }
}
