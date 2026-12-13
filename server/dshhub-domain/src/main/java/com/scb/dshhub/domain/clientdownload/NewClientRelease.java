package com.scb.dshhub.domain.clientdownload;

import java.time.LocalDate;

/**
 * Everything needed to persist one uploaded package. Split out from the entity constructor so the
 * app layer can pass storage coordinates without the domain knowing about multipart or S3.
 */
public record NewClientRelease(
        String platformId,
        String version,
        String fileName,
        String objectKey,
        String contentType,
        long sizeBytes,
        String sha256,
        String releaseNotes,
        LocalDate releasedAt,
        boolean published,
        String createdBy
) {
}
