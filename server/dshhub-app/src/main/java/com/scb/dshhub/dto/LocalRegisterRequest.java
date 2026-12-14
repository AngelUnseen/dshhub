package com.scb.dshhub.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

public record LocalRegisterRequest(
    @NotBlank(message = "{validation.auth.local.username.notBlank}")
    String username,
    @NotBlank(message = "{validation.auth.local.password.notBlank}")
    String password,
    // Optional: intranet deployments may not provide mailbox access. When a
    // value is supplied it must still look like an email address.
    @Email(message = "{validation.auth.local.email.invalid}")
    String email
) {}
