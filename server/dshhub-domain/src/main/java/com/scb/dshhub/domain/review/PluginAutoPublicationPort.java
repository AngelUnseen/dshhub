package com.scb.dshhub.domain.review;

/**
 * Plugin-side half of team-only automatic publication.
 *
 * <p>{@link TeamAutoPublicationService} owns the eligibility rules for both subject types and
 * decides whether a settled scan round may skip human review. Skills then go through
 * {@link ReviewService#approveAutomatically}; plugins need the app-layer publication steps
 * (visibility write-back, internal publication queue, icon activation, index rebuild), so the
 * decision stays in the domain and only the release is delegated here.
 *
 * <p>Implementations must be idempotent against a competing human decision: they take the task's
 * optimistic version and return {@code false} instead of throwing when another transaction won.
 */
public interface PluginAutoPublicationPort {

    /**
     * Approves the pending plugin review task and releases the version.
     *
     * @param scanTaskId identifier of the settled safe round, recorded as the decision basis
     * @return {@code false} when the task or the version was no longer pending, so no approval and
     *         no audit happened
     */
    boolean approveAutomatically(ReviewTask task, Long versionId, String scanTaskId);
}
