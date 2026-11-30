package com.iflytek.dshhub.domain.social.event;

public record SkillRatedEvent(Long skillId, String userId, short score) {}
