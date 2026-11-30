package com.iflytek.dshhub.dto;

public record SkillLifecycleMutationResponse(
        Long skillId,
        Long versionId,
        String action,
        String status
) {}
