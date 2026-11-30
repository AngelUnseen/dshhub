package com.iflytek.dshhub.domain.event;

import com.iflytek.dshhub.domain.skill.SkillVisibility;

/** Access changed without publishing a new package version. */
public record SkillVisibilityChangedEvent(Long skillId, SkillVisibility previousVisibility,
        SkillVisibility visibility, BusinessEventSnapshot snapshot) implements SkillBusinessEvent {
    public SkillVisibilityChangedEvent(Long skillId, SkillVisibility previousVisibility, SkillVisibility visibility) {
        this(skillId, previousVisibility, visibility, null);
    }
}
