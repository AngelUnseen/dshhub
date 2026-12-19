package com.scb.dshhub.infra.scanner;

public class SecurityScanException extends RuntimeException {

    /**
     * {@code null} keeps the historical policy: whether to retry is decided by the cause's HTTP
     * status ({@link #isScannerUnavailable()}). Only {@link #terminal} opts out explicitly.
     */
    private final Boolean retryable;

    public SecurityScanException(String message, Throwable cause) {
        this(message, cause, null);
    }

    public SecurityScanException(String message) {
        this(message, null, null);
    }

    private SecurityScanException(String message, Throwable cause, Boolean retryable) {
        super(message, cause);
        this.retryable = retryable;
    }

    /**
     * The artifact itself was rejected: the same bytes will be rejected again, so holding the task
     * for a recovery window only hides the real reason behind a misleading "scanner unavailable".
     *
     * <p>Carries a 400 cause so {@link #isScannerUnavailable()} stays false; the message is the
     * author/operator facing reason and must already be sanitised by the caller.
     */
    public static SecurityScanException terminal(String reason) {
        return new SecurityScanException(reason,
                new com.scb.dshhub.infra.http.HttpClientException(400, null), false);
    }

    /** Whether a later attempt could still succeed. Defaults to the historical status-based policy. */
    public boolean isRetryable() {
        return retryable == null || retryable;
    }

    /**
     * Returns true when retrying later is safer than permanently failing the skill version.
     */
    public boolean isScannerUnavailable() {
        if (!(getCause() instanceof com.scb.dshhub.infra.http.HttpClientException error)) {
            return false;
        }
        int status = error.getStatusCode();
        return status == 0 || status == 429 || status >= 500;
    }
}
