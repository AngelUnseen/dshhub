package com.scb.dshhub.domain.shared.exception;

import java.util.Map;

/**
 * Domain exception used when the server detects a violation of its own invariants.
 *
 * <p>Shared family member: nothing about it is market-specific. A background job that produced an
 * artifact failing the platform's own consistency rules uses it, so the failure keeps a stable
 * {@code errorCode} and machine-readable {@code details} without a dedicated exception class per
 * feature, and surfaces as {@code 500} if it ever reaches a request thread.
 */
public class DomainInternalException extends LocalizedDomainException {

    public DomainInternalException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    public DomainInternalException(String messageCode, String errorCode, Map<String, Object> details) {
        super(messageCode, errorCode, details);
    }

    @Override
    public int statusCode() {
        return 500;
    }
}
