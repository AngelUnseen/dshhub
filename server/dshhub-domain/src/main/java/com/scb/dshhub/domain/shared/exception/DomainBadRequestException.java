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

    public DomainBadRequestException(String messageCode, String errorCode,
                                     Map<String, Object> details, Object... messageArgs) {
        super(messageCode, errorCode, details, messageArgs);
    }

    @Override
    public int statusCode() {
        return 400;
    }
}
