package com.scb.dshhub.repository;

import com.scb.dshhub.domain.report.SkillReport;
import com.scb.dshhub.domain.review.PromotionRequest;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.dto.GovernanceInboxItemResponse;
import com.scb.dshhub.dto.PromotionResponseDto;
import com.scb.dshhub.dto.ReviewTaskResponse;
import java.util.List;

/**
 * Query-side repository for governance read models assembled from review,
 * promotion, skill, namespace, and user sources.
 */
public interface GovernanceQueryRepository {
    ReviewTaskResponse getReviewTaskResponse(ReviewTask task);

    List<ReviewTaskResponse> getReviewTaskResponses(List<ReviewTask> tasks);

    PromotionResponseDto getPromotionResponse(PromotionRequest request);

    List<PromotionResponseDto> getPromotionResponses(List<PromotionRequest> requests);

    GovernanceInboxItemResponse getReviewInboxItem(ReviewTask task);

    List<GovernanceInboxItemResponse> getReviewInboxItems(List<ReviewTask> tasks);

    GovernanceInboxItemResponse getPromotionInboxItem(PromotionRequest request);

    List<GovernanceInboxItemResponse> getPromotionInboxItems(List<PromotionRequest> requests);

    GovernanceInboxItemResponse getReportInboxItem(SkillReport report);

    List<GovernanceInboxItemResponse> getReportInboxItems(List<SkillReport> reports);
}
