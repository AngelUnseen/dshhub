package com.scb.dshhub.dto;

public record AuthProviderResponse(
        String id,
        String name,
        String authorizationUrl
) {}
