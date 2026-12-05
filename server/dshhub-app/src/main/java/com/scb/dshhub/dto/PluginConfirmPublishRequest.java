package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Request to confirm publish for a PRIVATE plugin version.
 */
public record PluginConfirmPublishRequest(
    @NotBlank(message = "Version is required")
    String version
) {}
