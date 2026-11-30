package com.iflytek.dshhub.compat.dto;

public record ClawHubDeleteResponse(
    boolean ok
) {
    public ClawHubDeleteResponse() {
        this(true);
    }
}
