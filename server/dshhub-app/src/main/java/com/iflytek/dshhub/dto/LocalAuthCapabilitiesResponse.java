package com.iflytek.dshhub.dto;

public record LocalAuthCapabilitiesResponse(
        boolean passwordLoginEnabled,
        boolean selfRegistrationEnabled,
        boolean registrationAvailable
) {}
