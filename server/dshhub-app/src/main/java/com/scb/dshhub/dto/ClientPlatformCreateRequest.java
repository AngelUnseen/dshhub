package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * New platform. The id is operator-chosen and immutable afterwards: it is part of the storage key,
 * so it must already look like a slug instead of being normalised later behind the operator's back.
 */
public record ClientPlatformCreateRequest(
        @NotBlank
        @Size(max = 32)
        @Pattern(regexp = "[a-z0-9](?:[a-z0-9-]*[a-z0-9])?", message = "{validation.client.download.platformId.pattern}")
        String id,
        @NotBlank @Size(max = 64) String label,
        @NotBlank @Size(max = 128) String requirement
) {
}
