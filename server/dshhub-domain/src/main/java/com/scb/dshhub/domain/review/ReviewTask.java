package com.scb.dshhub.domain.review;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "review_task")
public class ReviewTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "skill_version_id")
    private Long skillVersionId;

    @Column(name = "skill_id")
    private Long skillId;

    @Column(name = "skill_version", length = 64)
    private String skillVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "subject_type", nullable = false, length = 32)
    private ReviewSubjectType subjectType;


    @Column(name = "subject_id", nullable = false)
    private Long subjectId;

    @Column(name = "subject_version_id")
    private Long subjectVersionId;

    @Column(name = "subject_version", nullable = false, length = 64)
    private String subjectVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "review_kind", nullable = false, length = 32)
    private ReviewKind reviewKind;

    @Enumerated(EnumType.STRING)
    @Column(name = "previous_visibility", length = 20)
    private com.scb.dshhub.domain.skill.SkillVisibility previousVisibility;

    @Enumerated(EnumType.STRING)
    @Column(name = "requested_visibility", length = 20)
    private com.scb.dshhub.domain.skill.SkillVisibility requestedVisibility;

    @Column(name = "visibility_scan_task_id", length = 100)
    private String visibilityScanTaskId;

    @Column(name = "visibility_version_id")
    private Long visibilityVersionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "plugin_previous_visibility", length = 16)
    private com.scb.dshhub.domain.plugin.PluginVisibility pluginPreviousVisibility;
    @Enumerated(EnumType.STRING)
    @Column(name = "plugin_requested_visibility", length = 16)
    private com.scb.dshhub.domain.plugin.PluginVisibility pluginRequestedVisibility;
    @Column(name = "avatar_candidate_id")
    private Long avatarCandidateId;

    @Column(name = "avatar_removal_active_id")
    private Long avatarRemovalActiveId;
    @Column(name = "avatar_removal_pending_id")
    private Long avatarRemovalPendingId;

    @Column(name = "avatar_removal", nullable = false)
    private boolean avatarRemoval;

    @Column(name = "namespace_id", nullable = false)
    private Long namespaceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ReviewTaskStatus status = ReviewTaskStatus.PENDING;

    @Version
    @Column(nullable = false)
    private Integer version = 1;

    @Column(name = "submitted_by", nullable = false)
    private String submittedBy;

    @Column(name = "auto_publication_grant_id")
    private UUID autoPublicationGrantId;

    @Column(name = "submission_may_submit", nullable = false)
    private boolean submissionMaySubmit;

    @Column(name = "auto_publication_cancelled", nullable = false)
    private boolean autoPublicationCancelled;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision_method", length = 32)
    private ReviewDecisionMethod decisionMethod;

    @Column(name = "decision_scan_task_id", length = 100)
    private String decisionScanTaskId;

    @Column(name = "manual_review_notified", nullable = false)
    private boolean manualReviewNotified;

    @Column(name = "reviewed_by")
    private String reviewedBy;

    @Column(name = "review_comment", columnDefinition = "TEXT")
    private String reviewComment;

    @Column(name = "submitted_at", nullable = false)
    private Instant submittedAt = Instant.now();

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    protected ReviewTask() {}

    public ReviewTask(Long skillVersionId, Long namespaceId,
                      String submittedBy) {
        this.skillVersionId = skillVersionId;
        this.namespaceId = namespaceId;
        this.submittedBy = submittedBy;
    }

    public ReviewTask(Long skillVersionId, Long skillId, Long namespaceId,
                      String skillVersion, String submittedBy) {
        this(skillVersionId, skillId, namespaceId, skillVersion, submittedBy, ReviewKind.FIRST_PUBLISH);
    }

    /**
     * Creates a typed Skill version review with an explicit request kind.
     *
     * <p>提交方必须按“提交时该技能是否已有已发布版本”传入 {@link ReviewKind#forVersionSubmission}
     * 的结果；该值随任务落库，读取端不再重新推导。
     */
    public ReviewTask(Long skillVersionId, Long skillId, Long namespaceId,
                      String skillVersion, String submittedBy, ReviewKind reviewKind) {
        this.skillVersionId = skillVersionId;
        this.skillId = skillId;
        this.namespaceId = namespaceId;
        this.skillVersion = skillVersion;
        this.submittedBy = submittedBy;
        this.subjectType = ReviewSubjectType.SKILL_VERSION;
        this.subjectId = skillId;
        this.subjectVersionId = skillVersionId;
        this.subjectVersion = skillVersion;
        this.reviewKind = reviewKind;
    }

    /** Creates a typed Suite review without populating legacy Skill-specific columns. */
    public static ReviewTask forSuiteVersion(
            Long suiteVersionId,
            Long suiteId,
            Long namespaceId,
            String suiteVersion,
            String submittedBy
    ) {
        ReviewTask task = new ReviewTask();
        task.subjectType = ReviewSubjectType.SUITE_VERSION;
        task.subjectId = suiteId;
        task.subjectVersionId = suiteVersionId;
        task.subjectVersion = suiteVersion;
        task.namespaceId = namespaceId;
        task.submittedBy = submittedBy;
        task.reviewKind = ReviewKind.SUITE_PUBLISH;
        return task;
    }

    /**
     * Creates a typed Plugin review without populating legacy Skill-specific columns.
     *
     * <p>插件与技能共用同一组事项：提交时按是否存在已发布版本区分首次上架与版本更新。
     */
    public static ReviewTask forPluginVersion(
            Long pluginVersionId,
            Long pluginId,
            Long namespaceId,
            String pluginVersion,
            String submittedBy,
            ReviewKind reviewKind
    ) {
        ReviewTask task = new ReviewTask();
        task.subjectType = ReviewSubjectType.PLUGIN_VERSION;
        task.subjectId = pluginId;
        task.subjectVersionId = pluginVersionId;
        task.subjectVersion = pluginVersion;
        task.namespaceId = namespaceId;
        task.submittedBy = submittedBy;
        task.reviewKind = reviewKind;
        return task;
    }

    public static ReviewTask forPluginVisibility(com.scb.dshhub.domain.plugin.Plugin plugin,
            com.scb.dshhub.domain.plugin.PluginVersion version,
            com.scb.dshhub.domain.plugin.PluginVisibility target, String actor) {
        ReviewTask task = forPluginVersion(version.getId(), plugin.getId(), plugin.getNamespaceId(),
                "visibility:" + UUID.randomUUID(), actor, ReviewKind.VISIBILITY_CHANGE);
        task.pluginPreviousVisibility = plugin.getVisibility();
        task.pluginRequestedVisibility = target;
        return task;
    }
    public com.scb.dshhub.domain.plugin.PluginVisibility getPluginPreviousVisibility() { return pluginPreviousVisibility; }
    public com.scb.dshhub.domain.plugin.PluginVisibility getPluginRequestedVisibility() { return pluginRequestedVisibility; }

    public static ReviewTask forSkillMetadata(Long skillId, Long namespaceId, String actor, Long candidateId) {
        ReviewTask task = new ReviewTask();
        task.skillId = skillId;
        task.subjectType = ReviewSubjectType.SKILL_METADATA;
        task.subjectId = skillId;
        task.subjectVersion = "avatar:" + candidateId;
        task.namespaceId = namespaceId;
        task.submittedBy = actor;
        task.avatarCandidateId = candidateId;
        task.reviewKind = ReviewKind.AVATAR_CHANGE;
        return task;
    }

    public static ReviewTask forVisibility(com.scb.dshhub.domain.skill.Skill skill,
            com.scb.dshhub.domain.skill.SkillVisibility target, String actor) {
        ReviewTask task = forSkillMetadata(skill.getId(), skill.getNamespaceId(), actor, null);
        task.subjectVersion = "visibility:" + java.util.UUID.randomUUID();
        task.previousVisibility = skill.getVisibility();
        task.requestedVisibility = target;
        task.visibilityVersionId = skill.getLatestVersionId();
        task.reviewKind = ReviewKind.VISIBILITY_CHANGE;
        return task;
    }

    public ReviewKind getReviewKind() { return reviewKind; }

    public com.scb.dshhub.domain.skill.SkillVisibility getPreviousVisibility() { return previousVisibility; }
    public com.scb.dshhub.domain.skill.SkillVisibility getRequestedVisibility() { return requestedVisibility; }
    public String getVisibilityScanTaskId() { return visibilityScanTaskId; }
    public void setVisibilityScanTaskId(String taskId) { visibilityScanTaskId = taskId; }
    public Long getVisibilityVersionId() { return visibilityVersionId; }

    public Long getAvatarCandidateId() { return avatarCandidateId; }
    public void setAvatarCandidateId(Long candidateId) { this.avatarCandidateId = candidateId; }
    public Long getAvatarRemovalActiveId() { return avatarRemovalActiveId; }
    public Long getAvatarRemovalPendingId() { return avatarRemovalPendingId; }
    public void prepareAvatarRemoval(Long active, Long pending) {
        avatarRemoval = true; avatarRemovalActiveId = active; avatarRemovalPendingId = pending;
    }
    public boolean isAvatarRemoval() { return avatarRemoval; }
    public void setAvatarRemoval(boolean removal) { this.avatarRemoval = removal; }


    public Long getId() { return id; }

    public Long getSkillVersionId() { return skillVersionId; }

    public Long getSkillId() { return skillId; }

    public String getSkillVersion() { return skillVersion; }

    public ReviewSubjectType getSubjectType() { return subjectType; }


    public Long getSubjectId() { return subjectId; }

    public Long getSubjectVersionId() { return subjectVersionId; }

    public String getSubjectVersion() { return subjectVersion; }

    public Long getNamespaceId() { return namespaceId; }

    public ReviewTaskStatus getStatus() { return status; }

    public void setStatus(ReviewTaskStatus status) { this.status = status; }

    public Integer getVersion() { return version; }

    public String getSubmittedBy() { return submittedBy; }

    /**
     * Captures automatic eligibility at accepted submission time. The submit flag records the
     * accepted capability ceiling; credentials themselves are never persisted.
     */
    public void captureAutoPublicationEligibility(UUID grantId, boolean maySubmit) {
        this.autoPublicationGrantId = grantId;
        this.submissionMaySubmit = maySubmit;
    }

    public UUID getAutoPublicationGrantId() { return autoPublicationGrantId; }

    public boolean isSubmissionMaySubmit() { return submissionMaySubmit; }

    public boolean isAutoPublicationCancelled() { return autoPublicationCancelled; }

    /** Irreversibly cancels automatic eligibility; a later grant cannot clear it. */
    public void cancelAutoPublication() { this.autoPublicationCancelled = true; }

    /** Whether this task still carries uncancelled automatic eligibility from submission. */
    public boolean hasActiveAutoPublicationEligibility() {
        return autoPublicationGrantId != null && submissionMaySubmit && !autoPublicationCancelled;
    }

    public ReviewDecisionMethod getDecisionMethod() { return decisionMethod; }

    public String getDecisionScanTaskId() { return decisionScanTaskId; }

    public void recordDecision(ReviewDecisionMethod method, String scanTaskId) {
        this.decisionMethod = method;
        this.decisionScanTaskId = scanTaskId;
    }

    /** Meaningful only for tasks that captured a grant: whether fallback already notified reviewers. */
    public boolean isManualReviewNotified() { return manualReviewNotified; }

    public void markManualReviewNotified() { this.manualReviewNotified = true; }

    public String getReviewedBy() { return reviewedBy; }

    public void setReviewedBy(String reviewedBy) { this.reviewedBy = reviewedBy; }

    public String getReviewComment() { return reviewComment; }

    public void setReviewComment(String reviewComment) {
        this.reviewComment = reviewComment;
    }

    public Instant getSubmittedAt() { return submittedAt; }

    public Instant getReviewedAt() { return reviewedAt; }

    public void setReviewedAt(Instant reviewedAt) {
        this.reviewedAt = reviewedAt;
    }
}
