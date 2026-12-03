package com.scb.dshhub.auth.direct;

public record DirectAuthRequest(
    String username,
    String password
) {}
