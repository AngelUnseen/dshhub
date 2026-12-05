package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;

public record PluginVersionRereleaseRequest(
        @NotBlank(message = "{validation.required}")
        String targetVersion,
        boolean confirmWarnings
) {
}
