package com.scb.dshhub.domain.security;

import java.util.List;

/**
 * Result of one scanner call. {@code fingerprint} is optional: the plugin scanner derives one from
 * package coordinates, the skill scanner does not publish one.
 */
public record SecurityScanResponse(
        String scanId,
        SecurityVerdict verdict,
        int findingsCount,
        String maxSeverity,
        List<SecurityFinding> findings,
        double scanDurationSeconds,
        String fingerprint
) {

    public SecurityScanResponse {
        findings = findings == null ? List.of() : findings;
    }

    public SecurityScanResponse(String scanId,
                                SecurityVerdict verdict,
                                int findingsCount,
                                String maxSeverity,
                                List<SecurityFinding> findings,
                                double scanDurationSeconds) {
        this(scanId, verdict, findingsCount, maxSeverity, findings, scanDurationSeconds, null);
    }
}
