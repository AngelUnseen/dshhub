package com.scb.dshhub.repository;

import com.scb.dshhub.domain.review.ReviewTaskStatus;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.dto.ReviewProgressPageResponse;

/**
 * Query seam for author-facing review progress grouped by skill version.
 */
public interface ReviewProgressQueryRepository {

    ReviewProgressPageResponse findMyProgress(
            String userId,
            ReviewSubjectType subjectType,
            ReviewTaskStatus status,
            String query,
            int page,
            int size
    );
}
