package com.scb.dshhub.domain.shared.exception;

import java.util.Map;

/**
 * Domain exception used when the caller lacks permission for the requested business action.
 */
public class DomainForbiddenException extends LocalizedDomainException {

    public DomainForbiddenException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    public DomainForbiddenException(String messageCode, String errorCode, Map<String, Object> details) {
        super(messageCode, errorCode, details);
    }

    @Override
    public int statusCode() {
        return 403;
    }
}
