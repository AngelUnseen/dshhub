package com.iflytek.dshhub.repository;

import com.iflytek.dshhub.domain.review.ReviewTaskStatus;
import com.iflytek.dshhub.domain.review.ReviewSubjectType;
import com.iflytek.dshhub.dto.ReviewProgressPageResponse;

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
