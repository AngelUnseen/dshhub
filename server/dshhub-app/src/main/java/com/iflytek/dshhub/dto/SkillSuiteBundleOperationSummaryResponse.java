package com.iflytek.dshhub.dto;

import com.iflytek.dshhub.domain.suite.bundle.SkillSuiteBundleMode;
import com.iflytek.dshhub.domain.suite.bundle.SkillSuiteBundleOperationStatus;

import java.time.Instant;

/** Bundle operation summary shown in the current user's publishing task list. */
public record SkillSuiteBundleOperationSummaryResponse(
        String operationId,
        SkillSuiteBundleMode mode,
        String targetCoordinate,
        String targetVersion,
        SkillSuiteBundleOperationStatus status,
        String failureCode,
        String baseVersion,
        int totalMembers,
        int completedMembers,
        int waitingMembers,
        Instant updatedAt
) {
}
