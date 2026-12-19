package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewDecisionMethod;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.review.ReviewTaskStatus;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * JPA-backed repository for review tasks, including optimistic update support for moderation
 * decisions.
 */
@Repository
public interface ReviewTaskJpaRepository extends JpaRepository<ReviewTask, Long>, ReviewTaskRepository {

    List<ReviewTask> findByAvatarCandidateIdAndStatus(Long candidateId, ReviewTaskStatus status);

    Optional<ReviewTask> findBySkillVersionIdAndStatus(Long skillVersionId, ReviewTaskStatus status);

    List<ReviewTask> findBySkillIdAndStatus(Long skillId, ReviewTaskStatus status);

    @Override
    Optional<ReviewTask> findBySubjectTypeAndSubjectVersionIdAndStatus(
            ReviewSubjectType subjectType, Long subjectVersionId, ReviewTaskStatus status);

    @Override
    List<ReviewTask> findBySubjectTypeAndSubjectIdAndStatus(
            ReviewSubjectType subjectType, Long subjectId, ReviewTaskStatus status);

    @Override
    boolean existsBySubjectIdAndPluginRequestedVisibilityIsNotNullAndStatus(
            Long subjectId, ReviewTaskStatus status);

    Page<ReviewTask> findBySubmittedByAndStatus(String submittedBy, ReviewTaskStatus status, Pageable pageable);

    @Override
    List<ReviewTask> findByNamespaceIdAndSubmittedByAndStatus(
            Long namespaceId, String submittedBy, ReviewTaskStatus status);

    @Override
    @Modifying(flushAutomatically = true)
    @Query("""
        UPDATE ReviewTask t
        SET t.autoPublicationCancelled = true
        WHERE t.id = :id
          AND t.status = com.scb.dshhub.domain.review.ReviewTaskStatus.PENDING
    """)
    int cancelPendingAutoPublication(@Param("id") Long id);

    @Override
    @Modifying(flushAutomatically = true)
    @Query("""
        UPDATE ReviewTask t
        SET t.manualReviewNotified = true
        WHERE t.id = :id
          AND t.manualReviewNotified = false
          AND t.status = com.scb.dshhub.domain.review.ReviewTaskStatus.PENDING
    """)
    int markPendingManualReviewNotified(@Param("id") Long id);

    @Override
    @Modifying(flushAutomatically = true)
    @Query("""
        UPDATE ReviewTask t
        SET t.decisionMethod = :method,
            t.decisionScanTaskId = :scanTaskId
        WHERE t.id = :id
    """)
    int recordDecision(@Param("id") Long id,
                       @Param("method") ReviewDecisionMethod method,
                       @Param("scanTaskId") String scanTaskId);

    List<ReviewTask> findBySubmittedByAndSkillIdAndSkillVersionOrderBySubmittedAtDescIdDesc(
            String submittedBy, Long skillId, String skillVersion);

    List<ReviewTask> findBySkillIdAndSkillVersionOrderBySubmittedAtDescIdDesc(
            Long skillId, String skillVersion);

    List<ReviewTask> findBySubmittedByAndSubjectTypeAndSubjectIdAndSubjectVersionOrderBySubmittedAtDescIdDesc(
            String submittedBy,
            ReviewSubjectType subjectType,
            Long subjectId,
            String subjectVersion);

    List<ReviewTask> findBySubjectTypeAndSubjectIdAndSubjectVersionOrderBySubmittedAtDescIdDesc(
            ReviewSubjectType subjectType,
            Long subjectId,
            String subjectVersion);

    boolean existsByNamespaceId(Long namespaceId);

    void deleteBySkillVersionIdIn(Collection<Long> skillVersionIds);

    void deleteBySkillId(Long skillId);

    @Override
    void deleteBySubjectTypeAndSubjectId(ReviewSubjectType subjectType, Long subjectId);

    @Override
    void deleteBySubjectTypeAndSubjectVersionId(ReviewSubjectType subjectType, Long subjectVersionId);

    @Modifying(clearAutomatically = true)
    @Query("""
        UPDATE ReviewTask t
        SET t.status = :status,
            t.reviewedBy = :reviewedBy,
            t.reviewComment = :reviewComment,
            t.reviewedAt = CURRENT_TIMESTAMP,
            t.version = t.version + 1
        WHERE t.id = :id AND t.version = :expectedVersion
    """)
    int updateStatusWithVersion(@Param("id") Long id,
                               @Param("status") ReviewTaskStatus status,
                               @Param("reviewedBy") String reviewedBy,
                               @Param("reviewComment") String reviewComment,
                               @Param("expectedVersion") Integer expectedVersion);
}
