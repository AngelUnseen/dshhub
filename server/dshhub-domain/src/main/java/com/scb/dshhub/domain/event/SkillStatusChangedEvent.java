package com.scb.dshhub.domain.event;

import com.scb.dshhub.domain.skill.SkillStatus;

public record SkillStatusChangedEvent(Long skillId, SkillStatus oldStatus, SkillStatus newStatus,
                                      BusinessEventSnapshot snapshot) implements SkillBusinessEvent {
    public SkillStatusChangedEvent(Long skillId, SkillStatus oldStatus, SkillStatus newStatus) {
        this(skillId, oldStatus, newStatus, null);
    }
}
