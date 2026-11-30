package com.iflytek.dshhub.repository;

import com.iflytek.dshhub.domain.user.ProfileChangeRequest;
import com.iflytek.dshhub.dto.ProfileReviewSummaryResponse;
import java.util.List;

/**
 * Query-side repository for admin-facing profile review summaries.
 */
public interface ProfileReviewQueryRepository {
    List<ProfileReviewSummaryResponse> getProfileReviewSummaries(List<ProfileChangeRequest> requests);
}
