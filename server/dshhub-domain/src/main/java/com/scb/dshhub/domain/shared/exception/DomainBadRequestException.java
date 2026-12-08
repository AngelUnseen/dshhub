package com.scb.dshhub.domain.shared.exception;

import java.util.Map;

/**
 * Domain exception used when caller input violates business validation rules.
 */
public class DomainBadRequestException extends LocalizedDomainException {

    public DomainBadRequestException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    public DomainBadRequestException(String messageCode, String errorCode, Map<String, Object> details) {
        super(messageCode, errorCode, details);
    }

    @Override
    public int statusCode() {
        return 400;
    }
}
