package com.scb.dshhub.dto;

/**
 * Anonymous update check for the DSH desktop client.
 *
 * <p>{@code hasUpdate} is true whenever the live package version differs from the version the
 * client reports; version ordering (rollback detection) is not part of this contract.
 */
public record AppUpdateCheckResponse(
        boolean hasUpdate,
        String version,
        String downloadUrl,
        String sha256,
        String fileName,
        Long sizeBytes
) {
}
