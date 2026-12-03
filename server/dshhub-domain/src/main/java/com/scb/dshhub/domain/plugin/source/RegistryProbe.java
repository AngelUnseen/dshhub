package com.scb.dshhub.domain.plugin.source;

/** 启动自检匿名读的结果；失败即 fail-closed，不静默放行。 */
public record RegistryProbe(boolean anonymousReadable, int statusCode, String errorCode) {

    public static RegistryProbe ok(int statusCode) {
        return new RegistryProbe(true, statusCode, null);
    }

    public static RegistryProbe failed(String errorCode) {
        return new RegistryProbe(false, 0, errorCode);
    }
}
