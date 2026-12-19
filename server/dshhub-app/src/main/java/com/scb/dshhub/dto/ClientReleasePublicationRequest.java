package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotNull;

/** Explicit publication switch: a missing field is rejected rather than read as "unpublish". */
public record ClientReleasePublicationRequest(
        @NotNull Boolean published
) {
}
