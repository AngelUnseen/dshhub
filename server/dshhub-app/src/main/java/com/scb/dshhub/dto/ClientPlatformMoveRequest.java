package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** A one-step move. The client never sends an absolute index — the server owns ordering. */
public record ClientPlatformMoveRequest(
        @NotBlank
        @Pattern(regexp = "up|down", message = "{validation.client.download.direction}")
        String direction
) {
}
