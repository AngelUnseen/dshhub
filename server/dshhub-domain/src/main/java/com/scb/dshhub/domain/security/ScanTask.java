package com.scb.dshhub.domain.security;

import java.util.Map;

/**
 * One unit of scan work. {@code subjectType} decides which version table {@code versionId}
 * belongs to; the remaining fields are subject-agnostic on purpose.
 */
public record ScanTask(
        String taskId,
        Long versionId,
        String packagePath,
        String bundleKey,
        String publisherId,
        long createdAtMillis,
        Map<String, String> metadata,
        SecuritySubjectType subjectType
) {

    public ScanTask {
        metadata = metadata == null ? Map.of() : metadata;
        subjectType = subjectType == null ? SecuritySubjectType.SKILL_VERSION : subjectType;
    }

    /** Skill-version task without an explicit subject type. */
    public ScanTask(String taskId,
                    Long versionId,
                    String packagePath,
                    String bundleKey,
                    String publisherId,
                    long createdAtMillis,
                    Map<String, String> metadata) {
        this(taskId, versionId, packagePath, bundleKey, publisherId, createdAtMillis, metadata,
                SecuritySubjectType.SKILL_VERSION);
    }
}
