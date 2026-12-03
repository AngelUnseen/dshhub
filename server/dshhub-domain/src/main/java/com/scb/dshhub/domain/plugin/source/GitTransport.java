package com.scb.dshhub.domain.plugin.source;

/**
 * Git 来源的传输方式（design §3.4.1）。
 *
 * <p>v1 只交付 {@link #SSH_KEY}；{@link #HTTPS_TOKEN} 只保留端口形状，任何尝试装配它的
 * 启动路径都必须失败，不允许静默回退。
 */
public enum GitTransport {
    SSH_KEY("SSH_KEY"),
    HTTPS_TOKEN("HTTPS_TOKEN");

    private final String wireValue;

    GitTransport(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    /** 严格反向映射：未知取值直接拒绝，绝不猜默认。 */
    public static GitTransport fromConfig(String raw) {
        if (raw == null || raw.isBlank()) {
            return SSH_KEY;
        }
        if ("ssh".equalsIgnoreCase(raw.trim())) {
            return SSH_KEY;
        }
        if ("https".equalsIgnoreCase(raw.trim())) {
            return HTTPS_TOKEN;
        }
        throw new IllegalArgumentException("unknown plugin git transport: " + raw);
    }
}
