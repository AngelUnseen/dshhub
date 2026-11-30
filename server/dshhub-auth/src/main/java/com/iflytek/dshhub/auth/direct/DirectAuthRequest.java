package com.iflytek.dshhub.auth.direct;

public record DirectAuthRequest(
    String username,
    String password
) {}
