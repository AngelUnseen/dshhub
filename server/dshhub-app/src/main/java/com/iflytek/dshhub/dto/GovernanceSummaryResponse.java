package com.iflytek.dshhub.dto;

public record GovernanceSummaryResponse(
        long pendingReviews,
        long pendingPromotions,
        long pendingReports,
        long unreadNotifications
) {
}
