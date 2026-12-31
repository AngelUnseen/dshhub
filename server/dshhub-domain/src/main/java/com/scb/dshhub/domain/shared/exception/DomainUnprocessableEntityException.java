package com.scb.dshhub.domain.shared.exception;

/**
 * Domain exception for syntactically valid requests whose structured payload cannot be processed.
 */
public class DomainUnprocessableEntityException extends LocalizedDomainException {

    public DomainUnprocessableEntityException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    @Override
    public int statusCode() {
        return 422;
    }
}
