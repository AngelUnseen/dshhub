package com.scb.dshhub.domain.shared.exception;

import java.util.Map;

/**
 * Domain exception used when a required dependency or optional capability is currently switched off or unreachable.
 *
 * <p>Shared family member: the plugin market and the skill registry both throw it, so no
 * market-specific exception class is needed to express this HTTP status.
 */
public class DomainUnavailableException extends LocalizedDomainException {

    public DomainUnavailableException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    public DomainUnavailableException(String messageCode, String errorCode, Map<String, Object> details) {
        super(messageCode, errorCode, details);
    }

    @Override
    public int statusCode() {
        return 503;
    }
}
