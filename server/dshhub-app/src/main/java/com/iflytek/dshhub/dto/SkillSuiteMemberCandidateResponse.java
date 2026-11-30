package com.iflytek.dshhub.dto;

import com.iflytek.dshhub.domain.skill.SkillVisibility;

/** One exact published Skill version eligible for the target Suite audience. */
public record SkillSuiteMemberCandidateResponse(
        Long skillId,
        Long skillVersionId,
        String namespace,
        String slug,
        String displayName,
        String version,
        SkillVisibility visibility,
        boolean recommended
) {
}
