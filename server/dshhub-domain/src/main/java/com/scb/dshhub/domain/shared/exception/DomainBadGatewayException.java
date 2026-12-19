package com.scb.dshhub.domain.shared.exception;

import java.util.Map;

/**
 * Domain exception used when an upstream dependency rejected our credentials or returned an unusable response.
 *
 * <p>Shared family member: the plugin market and the skill registry both throw it, so no
 * market-specific exception class is needed to express this HTTP status.
 */
public class DomainBadGatewayException extends LocalizedDomainException {

    public DomainBadGatewayException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    public DomainBadGatewayException(String messageCode, String errorCode, Map<String, Object> details) {
        super(messageCode, errorCode, details);
    }

    @Override
    public int statusCode() {
        return 502;
    }
}
