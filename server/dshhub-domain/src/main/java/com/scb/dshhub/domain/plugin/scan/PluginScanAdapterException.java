package com.scb.dshhub.domain.plugin.scan;

/**
 * 扫描器调用失败（design §4.2 / §9.1 的错误码表）。
 *
 * <p>{@code retryable} 由 HTTP 码决定：{@code 503 busy} / {@code 504 scan_timeout} / {@code 500 crash}
 * 与网络错误可重试；{@code 400 unpack_failed} / {@code 422 invalid_package} / {@code 413 too_large}
 * 不可重试。{@code message} 必须是脱敏后的说明（不含 URL userinfo、不含 token）。
 */
public class PluginScanAdapterException extends RuntimeException {

    private final boolean retryable;
    private final String errorCode;

    public PluginScanAdapterException(boolean retryable, String errorCode, String message) {
        super(message);
        if (errorCode == null || errorCode.isBlank()) {
            throw new IllegalArgumentException("errorCode must not be blank");
        }
        this.retryable = retryable;
        this.errorCode = errorCode;
    }

    public PluginScanAdapterException(boolean retryable, String errorCode, String message, Throwable cause) {
        super(message, cause);
        if (errorCode == null || errorCode.isBlank()) {
            throw new IllegalArgumentException("errorCode must not be blank");
        }
        this.retryable = retryable;
        this.errorCode = errorCode;
    }

    public static PluginScanAdapterException retryable(String errorCode, String message) {
        return new PluginScanAdapterException(true, errorCode, message);
    }

    public static PluginScanAdapterException nonRetryable(String errorCode, String message) {
        return new PluginScanAdapterException(false, errorCode, message);
    }

    public boolean isRetryable() {
        return retryable;
    }

    public String errorCode() {
        return errorCode;
    }
}
