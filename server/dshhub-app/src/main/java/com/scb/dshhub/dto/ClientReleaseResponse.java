package com.scb.dshhub.dto;

import java.time.LocalDate;

/**
 * One package row.
 *
 * <p>{@code downloadUrl} is a path, not a stored value: the file endpoint resolves the object key
 * at request time, so rotating buckets or switching to presigned URLs never invalidates rows.
 */
public record ClientReleaseResponse(
        long id,
        String platformId,
        String version,
        String fileName,
        long sizeBytes,
        String sha256,
        LocalDate releasedAt,
        String releaseNotes,
        boolean published,
        long downloadCount,
        String downloadUrl
) {
}
