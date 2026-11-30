package com.iflytek.dshhub.dto;

public record AdminSkillMutationResponse(
    Long skillId,
    Long versionId,
    String action,
    String status
) {}
