package com.scb.dshhub.dto;

public record LocalAuthCapabilitiesResponse(
        boolean passwordLoginEnabled,
        boolean selfRegistrationEnabled,
        boolean registrationAvailable
) {}
