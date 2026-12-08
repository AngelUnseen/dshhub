package com.scb.dshhub.domain.shared.exception;

import java.util.Map;

/**
 * Base class for domain-layer exceptions that carry a localized message code and arguments.
 *
 * <p>An exception may additionally carry a <b>stable {@code errorCode}</b> and a free-form
 * {@code details} map. Both are optional and default to {@code null} / an empty map, so the
 * skill-side exceptions keep their existing three-field shape while the plugin market can
 * expose machine-readable codes through the same family ({@code DomainBadRequestException},
 * {@code DomainConflictException}, ...) instead of a dedicated exception class.
 *
 * <p>{@code errorCode} is rendered into the {@code ApiResponse} envelope as {@code errorCode};
 * {@code details} is rendered as {@code details}. Both are omitted from JSON when absent.
 */
public abstract class LocalizedDomainException extends RuntimeException implements LocalizedMessage {

    private final String messageCode;
    private final Object[] messageArgs;
    private final String errorCode;
    private final Map<String, Object> details;

    protected LocalizedDomainException(String messageCode, Object... messageArgs) {
        this(messageCode, null, Map.of(), messageArgs);
    }

    /**
     * @param messageCode localized message key, resolved by {@code ApiResponseFactory}
     * @param errorCode   stable machine-readable code, or {@code null} when the caller only
     *                    needs the localized message
     * @param details     extra machine-readable payload rendered as-is; never {@code null}
     * @param messageArgs arguments for the localized message
     */
    protected LocalizedDomainException(String messageCode,
                                       String errorCode,
                                       Map<String, Object> details,
                                       Object... messageArgs) {
        super(messageCode);
        this.messageCode = messageCode;
        this.messageArgs = messageArgs == null ? new Object[0] : messageArgs;
        this.errorCode = errorCode == null || errorCode.isBlank() ? null : errorCode;
        this.details = details == null || details.isEmpty() ? Map.of() : Map.copyOf(details);
    }

    public String messageCode() {
        return messageCode;
    }

    public Object[] messageArgs() {
        return messageArgs.clone();
    }

    /** Stable error code for client-side branching, or {@code null} when not applicable. */
    public String errorCode() {
        return errorCode;
    }

    /** Machine-readable payload rendered alongside the localized message; never {@code null}. */
    public Map<String, Object> details() {
        return details;
    }

    public abstract int statusCode();
}
