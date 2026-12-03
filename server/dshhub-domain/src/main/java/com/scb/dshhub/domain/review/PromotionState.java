package com.scb.dshhub.domain.review;

public record PromotionState(String requestKind, Long targetSkillId,
                             String targetCurrentVersion, Long pendingPromotionId) {}
