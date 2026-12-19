package com.scb.dshhub.dto;

import com.scb.dshhub.domain.skill.SkillVisibility;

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
