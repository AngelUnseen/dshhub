package com.iflytek.dshhub.dto;

public record MergeApprovalDetailsResponse(
    Long mergeRequestId,
    String primaryUserId,
    String primaryDisplayName,
    String expiresAt
) {}
