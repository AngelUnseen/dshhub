package com.iflytek.dshhub.dto;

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
        String scanVerdict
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
                null, null, null, null);
    }

    public ReviewTaskResponse withReviewPermission(boolean allowed) {
        return new ReviewTaskResponse(id, skillVersionId, namespace, skillSlug, version, status,
                submittedBy, submittedByName, reviewedBy, reviewedByName, reviewComment,
                submittedAt, reviewedAt, subjectType, subjectId, subjectVersionId, subjectSlug,
                avatarCandidateId, avatarRemoval, previousVisibility, requestedVisibility,
                displayName, summary, reviewKind, allowed,
                decisionMethod, decisionScanTaskId, autoPublicationGrantId, scanVerdict);
    }

    public ReviewTaskResponse withPresentation(String displayName, String summary, String reviewKind, String scanVerdict) {
        return new ReviewTaskResponse(id, skillVersionId, namespace, skillSlug, version, status,
                submittedBy, submittedByName, reviewedBy, reviewedByName, reviewComment,
                submittedAt, reviewedAt, subjectType, subjectId, subjectVersionId, subjectSlug,
                avatarCandidateId, avatarRemoval, previousVisibility, requestedVisibility,
                displayName, summary, reviewKind, canReview,
                decisionMethod, decisionScanTaskId, autoPublicationGrantId, scanVerdict);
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
                method, scanTaskId, grantId, scanVerdict);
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
