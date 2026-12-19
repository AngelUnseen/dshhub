package com.scb.dshhub.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

/**
 * Administrative local-account creation payload. The email is optional because
 * intranet deployments may not provide mailbox access.
 */
public record AdminUserCreateRequest(
        @NotBlank(message = "{validation.auth.local.username.notBlank}")
        String username,
        @NotBlank(message = "{validation.auth.local.password.notBlank}")
        String password,
        @Email(message = "{validation.auth.local.email.invalid}")
        String email
) {
}
