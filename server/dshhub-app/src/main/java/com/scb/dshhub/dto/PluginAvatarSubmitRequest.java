package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;

/** Independently apply a private staged plugin avatar. */
public record PluginAvatarSubmitRequest(@NotBlank String uploadId) {}
