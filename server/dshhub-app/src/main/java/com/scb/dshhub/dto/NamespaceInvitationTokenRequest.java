package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;

public record NamespaceInvitationTokenRequest(@NotBlank String token) {}
