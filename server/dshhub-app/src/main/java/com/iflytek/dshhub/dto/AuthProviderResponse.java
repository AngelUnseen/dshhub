package com.iflytek.dshhub.dto;

public record AuthProviderResponse(
        String id,
        String name,
        String authorizationUrl
) {}
