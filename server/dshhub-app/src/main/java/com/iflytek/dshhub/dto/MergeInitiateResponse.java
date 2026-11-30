package com.iflytek.dshhub.dto;

public record MergeInitiateResponse(
    Long mergeRequestId,
    String secondaryUserId,
    String expiresAt
) {}
