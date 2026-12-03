package com.scb.dshhub.dto;

import com.scb.dshhub.domain.security.SecurityFinding;
import com.scb.dshhub.domain.security.SecurityVerdict;

import java.time.Instant;
import java.util.List;

public record SecurityAuditResponse(
        Long id,
        String scanId,
        String scannerType,
        SecurityVerdict verdict,
        Boolean isSafe,
        String maxSeverity,
        Integer findingsCount,
        List<SecurityFinding> findings,
        Double scanDurationSeconds,
        String failureReason,
        Instant scannedAt,
        Instant createdAt
) {
}
