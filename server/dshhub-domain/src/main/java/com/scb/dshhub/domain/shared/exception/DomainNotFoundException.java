package com.scb.dshhub.domain.shared.exception;

import java.util.Map;

/**
 * Domain exception used when a required business entity cannot be found.
 */
public class DomainNotFoundException extends LocalizedDomainException {

    public DomainNotFoundException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    public DomainNotFoundException(String messageCode, String errorCode, Map<String, Object> details) {
        super(messageCode, errorCode, details);
    }

    @Override
    public int statusCode() {
        return 404;
    }
}
