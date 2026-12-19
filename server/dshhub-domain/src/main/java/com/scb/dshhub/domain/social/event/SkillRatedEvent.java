package com.scb.dshhub.domain.social.event;

public record SkillRatedEvent(Long skillId, String userId, short score) {}
