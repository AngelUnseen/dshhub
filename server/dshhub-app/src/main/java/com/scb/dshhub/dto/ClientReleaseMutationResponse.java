package com.scb.dshhub.dto;

/**
 * Publish/unpublish outcome.
 *
 * <p>{@code replacedVersion} names the version that going live displaced, so the UI can say
 * "v1.2.0 已替换 v1.1.4" instead of silently changing what the landing page offers.
 */
public record ClientReleaseMutationResponse(
        ClientReleaseResponse release,
        String replacedVersion
) {
}
