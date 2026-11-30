package com.iflytek.dshhub.domain.review;

public record PromotionState(String requestKind, Long targetSkillId,
                             String targetCurrentVersion, Long pendingPromotionId) {}
