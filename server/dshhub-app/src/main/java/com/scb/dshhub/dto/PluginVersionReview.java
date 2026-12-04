package com.scb.dshhub.dto;

import java.time.Instant;
import java.util.List;

public record PluginVersionReview(String packageName, String version, String tarballSha512,
        String scanFingerprint, String scanToolVersion, Instant scannedAt, String verdict,
        List<String> capabilities, List<String> redLines,
        Long submissionId, String report, boolean reportTruncated,
        String previousVisibility, String requestedVisibility) {
    public PluginVersionReview(String packageName, String version, String tarballSha512,
            String scanFingerprint, String scanToolVersion, Instant scannedAt, String verdict,
            List<String> capabilities, List<String> redLines,
            Long submissionId, String report, boolean reportTruncated) {
        this(packageName, version, tarballSha512, scanFingerprint, scanToolVersion, scannedAt, verdict,
                capabilities, redLines, submissionId, report, reportTruncated, null, null);
    }
}
