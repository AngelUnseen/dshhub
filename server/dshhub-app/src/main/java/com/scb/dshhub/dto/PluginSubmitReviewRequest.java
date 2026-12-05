package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Request to submit a plugin version for review.
 */
public record PluginSubmitReviewRequest(
    @NotBlank(message = "Version is required")
    String version
) {}
