package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Editable platform copy; the id and the order are deliberately not part of this payload. */
public record ClientPlatformUpdateRequest(
        @NotBlank @Size(max = 64) String label,
        @NotBlank @Size(max = 128) String requirement
) {
}
