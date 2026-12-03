package com.scb.dshhub.dto;

import java.time.Instant;

public record ReviewTaskResponse(
        Long id,
        Long skillVersionId,
        String namespace,
        String skillSlug,
        String version,
        String status,
        String submittedBy,
        String submittedByName,
        String reviewedBy,
        String reviewedByName,
        String reviewComment,
        Instant submittedAt,
        Instant reviewedAt,
        String subjectType,
        Long subjectId,
        Long subjectVersionId,
        String subjectSlug,
        Long avatarCandidateId,
        boolean avatarRemoval,
        String previousVisibility,
        String requestedVisibility,
        String displayName,
        String summary,
        String reviewKind,
        boolean canReview,
        String decisionMethod,
        String decisionScanTaskId,
        String autoPublicationGrantId,
        String scanVerdict,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        PluginVersionReview pluginVersion,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Boolean isAuthor,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        String canReviewReasonCode,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Boolean canViewStagedFiles
) {
    public ReviewTaskResponse(Long id, Long skillVersionId, String namespace, String skillSlug,
            String version, String status, String submittedBy, String submittedByName,
            String reviewedBy, String reviewedByName, String reviewComment, Instant submittedAt,
            Instant reviewedAt, String subjectType, Long subjectId, Long subjectVersionId,
            String subjectSlug, Long avatarCandidateId, boolean avatarRemoval,
            String previousVisibility, String requestedVisibility) {
        this(id, skillVersionId, namespace, skillSlug, version, status, submittedBy, submittedByName,
                reviewedBy, reviewedByName, reviewComment, submittedAt, reviewedAt, subjectType,
                subjectId, subjectVersionId, subjectSlug, avatarCandidateId, avatarRemoval,
                previousVisibility, requestedVisibility, null, null, null, false,
                null, null, null, null, null, null, null, null);
    }

    public record PluginVersionReview(String packageName, String version, String tarballSha512,
            String scanFingerprint, String scanToolVersion, Instant scannedAt, String verdict,
            java.util.List<String> capabilities, java.util.List<String> redLines,
            Long submissionId, String report, boolean reportTruncated) {}

    public ReviewTaskResponse withPluginVersion(PluginVersionReview detail, Boolean author) {
        return withPluginVersion(detail, author, null, null);
    }

    public ReviewTaskResponse withPluginVersion(PluginVersionReview detail, Boolean author,
            String reasonCode, Boolean viewFiles) {
        return new ReviewTaskResponse(id, skillVersionId, namespace, skillSlug, version, status,
                submittedBy, submittedByName, reviewedBy, reviewedByName, reviewComment,
                submittedAt, reviewedAt, subjectType, subjectId, subjectVersionId, subjectSlug,
                avatarCandidateId, avatarRemoval, previousVisibility, requestedVisibility,
                displayName, summary, reviewKind, canReview,
                decisionMethod, decisionScanTaskId, autoPublicationGrantId, scanVerdict, detail, author, reasonCode, viewFiles);
    }

    public ReviewTaskResponse withReviewPermission(boolean allowed) {
        return new ReviewTaskResponse(id, skillVersionId, namespace, skillSlug, version, status,
                submittedBy, submittedByName, reviewedBy, reviewedByName, reviewComment,
                submittedAt, reviewedAt, subjectType, subjectId, subjectVersionId, subjectSlug,
                avatarCandidateId, avatarRemoval, previousVisibility, requestedVisibility,
                displayName, summary, reviewKind, allowed,
                decisionMethod, decisionScanTaskId, autoPublicationGrantId, scanVerdict, pluginVersion, isAuthor, canReviewReasonCode, canViewStagedFiles);
    }

    public ReviewTaskResponse withPresentation(String displayName, String summary, String reviewKind, String scanVerdict) {
        return new ReviewTaskResponse(id, skillVersionId, namespace, skillSlug, version, status,
                submittedBy, submittedByName, reviewedBy, reviewedByName, reviewComment,
                submittedAt, reviewedAt, subjectType, subjectId, subjectVersionId, subjectSlug,
                avatarCandidateId, avatarRemoval, previousVisibility, requestedVisibility,
                displayName, summary, reviewKind, canReview,
                decisionMethod, decisionScanTaskId, autoPublicationGrantId, scanVerdict, pluginVersion, isAuthor, canReviewReasonCode, canViewStagedFiles);
    }

    /**
     * Adds the structured decision basis. {@code reviewedBy} stays empty for a system decision, so
     * consumers must use {@code decisionMethod} rather than inferring a human from the submitter.
     */
    public ReviewTaskResponse withDecision(String method, String scanTaskId, String grantId) {
        return new ReviewTaskResponse(id, skillVersionId, namespace, skillSlug, version, status,
                submittedBy, submittedByName, reviewedBy, reviewedByName, reviewComment,
                submittedAt, reviewedAt, subjectType, subjectId, subjectVersionId, subjectSlug,
                avatarCandidateId, avatarRemoval, previousVisibility, requestedVisibility,
                displayName, summary, reviewKind, canReview,
                method, scanTaskId, grantId, scanVerdict, pluginVersion, isAuthor, canReviewReasonCode, canViewStagedFiles);
    }

    public ReviewTaskResponse(Long id, Long skillVersionId, String namespace, String skillSlug, String version, String status, String submittedBy, String submittedByName, String reviewedBy, String reviewedByName, String reviewComment, Instant submittedAt, Instant reviewedAt, String subjectType, Long subjectId, Long subjectVersionId, String subjectSlug) {
        this(id, skillVersionId, namespace, skillSlug, version, status, submittedBy, submittedByName, reviewedBy, reviewedByName, reviewComment, submittedAt, reviewedAt, subjectType, subjectId, subjectVersionId, subjectSlug, null, false, null, null);
    }

    public ReviewTaskResponse(Long id, Long skillVersionId, String namespace, String skillSlug, String version,
            String status, String submittedBy, String submittedByName, String reviewedBy, String reviewedByName,
            String reviewComment, Instant submittedAt, Instant reviewedAt, String subjectType, Long subjectId,
            Long subjectVersionId, String subjectSlug, Long avatarCandidateId, boolean avatarRemoval) {
        this(id, skillVersionId, namespace, skillSlug, version, status, submittedBy, submittedByName,
                reviewedBy, reviewedByName, reviewComment, submittedAt, reviewedAt, subjectType, subjectId,
                subjectVersionId, subjectSlug, avatarCandidateId, avatarRemoval, null, null);
    }

    /** Backward-compatible constructor for Skill-only callers and tests. */
    public ReviewTaskResponse(
            Long id,
            Long skillVersionId,
            String namespace,
            String skillSlug,
            String version,
            String status,
            String submittedBy,
            String submittedByName,
            String reviewedBy,
            String reviewedByName,
            String reviewComment,
            Instant submittedAt,
            Instant reviewedAt
    ) {
        this(id, skillVersionId, namespace, skillSlug, version, status,
                submittedBy, submittedByName, reviewedBy, reviewedByName,
                reviewComment, submittedAt, reviewedAt,
                "SKILL_VERSION", null, skillVersionId, skillSlug, null, false);
    }
}
