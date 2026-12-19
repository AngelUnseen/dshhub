package com.scb.dshhub.domain.shared.exception;

import java.util.Map;

/**
 * Domain exception used when the requested artifact was permanently removed and will not come back.
 *
 * <p>Shared family member: the plugin market and the skill registry both throw it, so no
 * market-specific exception class is needed to express this HTTP status.
 */
public class DomainGoneException extends LocalizedDomainException {

    public DomainGoneException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    public DomainGoneException(String messageCode, String errorCode, Map<String, Object> details) {
        super(messageCode, errorCode, details);
    }

    @Override
    public int statusCode() {
        return 410;
    }
}
