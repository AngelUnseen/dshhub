package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.security.ScannerType;
import com.scb.dshhub.domain.security.SecurityAudit;
import com.scb.dshhub.domain.security.SecurityAuditRepository;
import com.scb.dshhub.domain.security.SecuritySubjectType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface SecurityAuditJpaRepository extends JpaRepository<SecurityAudit, Long>, SecurityAuditRepository {

    @Override
    Optional<SecurityAudit> findByVersionIdAndSubjectType(Long versionId, SecuritySubjectType subjectType);

    @Override
    Optional<SecurityAudit> findByScanId(String scanId);

    @Override
    Optional<SecurityAudit> findByTaskId(String taskId);

    @Override
    boolean existsByVersionIdAndSubjectType(Long versionId, SecuritySubjectType subjectType);

    @Override
    @Query("""
            SELECT sa FROM SecurityAudit sa
            WHERE sa.versionId = :versionId
              AND sa.scannerType = :scannerType
              AND sa.deletedAt IS NULL
            ORDER BY sa.createdAt DESC
            LIMIT 1
            """)
    Optional<SecurityAudit> findLatestActiveByVersionIdAndScannerType(
            @Param("versionId") Long versionId,
            @Param("scannerType") ScannerType scannerType);

    @Override
    @Query("""
            SELECT sa FROM SecurityAudit sa
            WHERE sa.versionId = :versionId
              AND sa.subjectType = :subjectType
              AND sa.scannerType = :scannerType
              AND sa.deletedAt IS NULL
            ORDER BY sa.createdAt DESC
            LIMIT 1
            """)
    Optional<SecurityAudit> findLatestActiveByVersionIdAndSubjectTypeAndScannerType(
            @Param("versionId") Long versionId,
            @Param("subjectType") SecuritySubjectType subjectType,
            @Param("scannerType") ScannerType scannerType);

    @Override
    @Query("""
            SELECT sa FROM SecurityAudit sa
            WHERE sa.versionId = :versionId
              AND sa.subjectType = :subjectType
              AND sa.deletedAt IS NULL
              AND sa.createdAt = (
                  SELECT MAX(sa2.createdAt) FROM SecurityAudit sa2
                  WHERE sa2.versionId = sa.versionId
                    AND sa2.subjectType = sa.subjectType
                    AND sa2.scannerType = sa.scannerType
                    AND sa2.deletedAt IS NULL
              )
            ORDER BY sa.scannerType
            """)
    List<SecurityAudit> findLatestActiveByVersionIdAndSubjectType(
            @Param("versionId") Long versionId,
            @Param("subjectType") SecuritySubjectType subjectType);

    @Override
    @Query("""
            SELECT sa FROM SecurityAudit sa
            WHERE sa.versionId = :versionId
              AND sa.subjectType = :subjectType
              AND sa.deletedAt IS NULL
            ORDER BY sa.createdAt DESC
            """)
    List<SecurityAudit> findAllActiveByVersionIdAndSubjectType(
            @Param("versionId") Long versionId,
            @Param("subjectType") SecuritySubjectType subjectType);

    @Override
    default List<SecurityAudit> saveAll(List<SecurityAudit> audits) {
        return saveAllAndFlush(audits);
    }

    @Override
    void deleteByVersionIdAndSubjectType(Long versionId, SecuritySubjectType subjectType);
}
