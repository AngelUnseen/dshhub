package com.scb.dshhub.domain.security;

import java.util.List;
import java.util.Optional;

/**
 * Audit storage keyed by (versionId, subjectType). Both version tables have their own id
 * sequences, so the subject type is part of every lookup that does not already carry a
 * scanner type.
 */
public interface SecurityAuditRepository {
    SecurityAudit save(SecurityAudit audit);

    List<SecurityAudit> saveAll(List<SecurityAudit> audits);

    Optional<SecurityAudit> findByVersionIdAndSubjectType(Long versionId, SecuritySubjectType subjectType);

    Optional<SecurityAudit> findByScanId(String scanId);

    Optional<SecurityAudit> findByTaskId(String taskId);

    boolean existsByTaskIdAndScannedAtIsNotNull(String taskId);

    boolean existsByVersionIdAndSubjectType(Long versionId, SecuritySubjectType subjectType);

    /**
     * Find the latest active audit for a version + scanner type combination.
     */
    Optional<SecurityAudit> findLatestActiveByVersionIdAndScannerType(Long versionId, ScannerType scannerType);

    /**
     * Same lookup, scoped to a subject type. Both version tables have independent id sequences, so
     * callers that can be reached with either subject must pass it explicitly.
     */
    Optional<SecurityAudit> findLatestActiveByVersionIdAndSubjectTypeAndScannerType(
            Long versionId, SecuritySubjectType subjectType, ScannerType scannerType);

    /**
     * Find all active audits for a version (all scanner types, latest per type).
     */
    List<SecurityAudit> findLatestActiveByVersionIdAndSubjectType(Long versionId, SecuritySubjectType subjectType);

    /**
     * Find all active audits for a version (all records, all types).
     */
    List<SecurityAudit> findAllActiveByVersionIdAndSubjectType(Long versionId, SecuritySubjectType subjectType);

    /**
     * Physically delete all audit records for a version (used during hard delete).
     */
    void deleteByVersionIdAndSubjectType(Long versionId, SecuritySubjectType subjectType);
}
