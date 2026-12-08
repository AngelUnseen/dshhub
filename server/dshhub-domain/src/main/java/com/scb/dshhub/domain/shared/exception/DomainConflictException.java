package com.scb.dshhub.domain.shared.exception;

import java.util.Map;

/**
 * Domain exception used when a concurrent request prevents a safe state change.
 */
public class DomainConflictException extends LocalizedDomainException {

    public DomainConflictException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    public DomainConflictException(String messageCode, String errorCode, Map<String, Object> details) {
        super(messageCode, errorCode, details);
    }

    @Override
    public int statusCode() {
        return 409;
    }
}
