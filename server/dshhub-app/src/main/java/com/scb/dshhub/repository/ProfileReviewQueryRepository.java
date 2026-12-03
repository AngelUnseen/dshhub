package com.scb.dshhub.repository;

import com.scb.dshhub.domain.user.ProfileChangeRequest;
import com.scb.dshhub.dto.ProfileReviewSummaryResponse;
import java.util.List;

/**
 * Query-side repository for admin-facing profile review summaries.
 */
public interface ProfileReviewQueryRepository {
    List<ProfileReviewSummaryResponse> getProfileReviewSummaries(List<ProfileChangeRequest> requests);
}
