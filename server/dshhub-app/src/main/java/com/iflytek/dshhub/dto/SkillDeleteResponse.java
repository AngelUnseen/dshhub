package com.iflytek.dshhub.dto;

public record SkillDeleteResponse(
        Long skillId,
        String namespace,
        String slug,
        boolean deleted
) {
}
