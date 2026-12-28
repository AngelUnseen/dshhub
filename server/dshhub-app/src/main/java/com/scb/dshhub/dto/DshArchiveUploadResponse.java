package com.scb.dshhub.dto;

import java.time.Instant;

/** 归档上报 #1 的响应。 */
public record DshArchiveUploadResponse(
        Long id,
        String sessionId,
        String sha256,
        boolean duplicate,
        String parseStatus,
        Instant receivedAt
) {
}
