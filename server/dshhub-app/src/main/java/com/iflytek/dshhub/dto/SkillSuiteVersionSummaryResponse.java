package com.iflytek.dshhub.dto;

import com.iflytek.dshhub.domain.skill.SkillVisibility;

import java.time.Instant;

/** Viewer-filtered Suite version history item. */
public record SkillSuiteVersionSummaryResponse(
        Long id,
        String version,
        String status,
        SkillVisibility visibility,
        String changelog,
        String createdBy,
        String createdByName,
        Instant publishedAt,
        Instant yankedAt,
        Instant createdAt
) {
}
