package com.scb.dshhub.dto;

/** One landing entry: a platform plus the single package currently offered for it. */
public record ClientPlatformDownloadResponse(
        ClientPlatformResponse platform,
        ClientReleaseResponse release
) {
}
