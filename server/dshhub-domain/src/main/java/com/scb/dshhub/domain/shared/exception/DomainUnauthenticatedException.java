package com.scb.dshhub.domain.shared.exception;

import java.util.Map;

/**
 * Domain exception used when the caller has no valid credential for the requested business action.
 *
 * <p>Shared family member: the plugin market and the skill registry both throw it, so no
 * market-specific exception class is needed to express this HTTP status.
 */
public class DomainUnauthenticatedException extends LocalizedDomainException {

    public DomainUnauthenticatedException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    public DomainUnauthenticatedException(String messageCode, String errorCode, Map<String, Object> details) {
        super(messageCode, errorCode, details);
    }

    @Override
    public int statusCode() {
        return 401;
    }
}
