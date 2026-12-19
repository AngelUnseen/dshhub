package com.scb.dshhub.dto;

import com.scb.dshhub.domain.skill.SkillTag;

import java.time.Instant;

public record TagResponse(
        Long id,
        String tagName,
        Long versionId,
        Instant createdAt
) {
    public static TagResponse from(SkillTag tag) {
        return new TagResponse(
                tag.getId(),
                tag.getTagName(),
                tag.getVersionId(),
                tag.getCreatedAt()
        );
    }
}
