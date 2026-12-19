package com.scb.dshhub.domain.shared.exception;

import java.util.Map;

/**
 * Domain exception used when the caller exceeded a documented submission rate limit.
 *
 * <p>Shared family member: the plugin market and the skill registry both throw it, so no
 * market-specific exception class is needed to express this HTTP status.
 */
public class DomainRateLimitedException extends LocalizedDomainException {

    public DomainRateLimitedException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    public DomainRateLimitedException(String messageCode, String errorCode, Map<String, Object> details) {
        super(messageCode, errorCode, details);
    }

    @Override
    public int statusCode() {
        return 429;
    }
}
