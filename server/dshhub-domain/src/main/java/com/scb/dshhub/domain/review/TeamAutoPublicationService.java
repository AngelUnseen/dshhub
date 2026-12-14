package com.scb.dshhub.domain.review;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.security.ScannerType;
import com.scb.dshhub.domain.security.SecurityAudit;
import com.scb.dshhub.domain.security.SecurityAuditRepository;
import com.scb.dshhub.domain.security.SecuritySubjectType;
import com.scb.dshhub.domain.security.SecurityVerdict;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillRepository;
import com.scb.dshhub.domain.skill.SkillStatus;
import com.scb.dshhub.domain.skill.SkillVersion;
import com.scb.dshhub.domain.skill.SkillVersionRepository;
import com.scb.dshhub.domain.skill.SkillVersionStatus;
import com.scb.dshhub.domain.skill.SkillVisibility;
import com.scb.dshhub.domain.user.UserAccount;
import com.scb.dshhub.domain.user.UserAccountRepository;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Decides system approval of team-only automatic publication after a scan round completes.
 *
 * <p>The scan service calls {@link #lockForScanCompletion} before it mutates a version, then
 * {@link #onCurrentScanCompleted} or {@link #onCurrentScanFailed} only when that callback changed
 * the current round's version state. Locks are taken in namespace, container, version order,
 * matching grant revocation (namespace) and human review/withdrawal/upload (container). Every failed
 * precondition hands the task to normal review instead of throwing, so the scan transaction always
 * commits.
 *
 * <p>Skills and plugins run the same rules over different aggregations: the rejection reasons are
 * shared, the approval target is not. Plugin collaborators are injected optionally so a
 * skill-only deployment (and its slice tests) keeps working unchanged.
 */
@Service
public class TeamAutoPublicationService {

    private static final Logger log = LoggerFactory.getLogger(TeamAutoPublicationService.class);

    private final ReviewTaskRepository reviewTaskRepository;
    private final NamespaceRepository namespaceRepository;
    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;
    private final SecurityAuditRepository securityAuditRepository;
    private final UserAccountRepository userAccountRepository;
    private final TeamAutoPublicationPolicy policy;
    private final ReviewAutoPublicationHandoff handoff;
    private final ReviewService reviewService;
    private final AuditLogService auditLogService;
    private final EntityManager entityManager;
    private PluginRepository pluginRepository;
    private PluginVersionRepository pluginVersionRepository;
    private PluginAutoPublicationPort pluginAutoPublication;

    public TeamAutoPublicationService(ReviewTaskRepository reviewTaskRepository,
                                      NamespaceRepository namespaceRepository,
                                      SkillRepository skillRepository,
                                      SkillVersionRepository skillVersionRepository,
                                      SecurityAuditRepository securityAuditRepository,
                                      UserAccountRepository userAccountRepository,
                                      TeamAutoPublicationPolicy policy,
                                      ReviewAutoPublicationHandoff handoff,
                                      ReviewService reviewService,
                                      AuditLogService auditLogService,
                                      EntityManager entityManager) {
        this.reviewTaskRepository = reviewTaskRepository;
        this.namespaceRepository = namespaceRepository;
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
        this.securityAuditRepository = securityAuditRepository;
        this.userAccountRepository = userAccountRepository;
        this.policy = policy;
        this.handoff = handoff;
        this.reviewService = reviewService;
        this.auditLogService = auditLogService;
        this.entityManager = entityManager;
    }

    /** Plugin branch collaborators; absent means plugin automatic publication is not wired. */
    @Autowired(required = false)
    public void setPluginRepositories(PluginRepository pluginRepository,
                                      PluginVersionRepository pluginVersionRepository) {
        this.pluginRepository = pluginRepository;
        this.pluginVersionRepository = pluginVersionRepository;
    }

    /** Plugin release step; absent means plugin automatic publication is not wired. */
    @Autowired(required = false)
    public void setPluginAutoPublication(PluginAutoPublicationPort pluginAutoPublication) {
        this.pluginAutoPublication = pluginAutoPublication;
    }

    private boolean pluginBranchEnabled() {
        return pluginRepository != null && pluginVersionRepository != null && pluginAutoPublication != null;
    }

    /**
     * Serializes scan completion with grant changes and lifecycle operations for eligible work.
     * The grant snapshot is immutable once written, so an unlocked read decides whether to lock.
     */
    public void lockForScanCompletion(Long versionId, SecurityAudit audit) {
        Optional<ReviewTask> candidate = eligiblePendingTask(versionId);
        if (candidate.isEmpty()) {
            return;
        }
        ReviewTask task = candidate.get();
        namespaceRepository.findLockedById(task.getNamespaceId()).ifPresent(entityManager::refresh);
        skillRepository.findLockedById(task.getSkillId()).ifPresent(entityManager::refresh);
        skillVersionRepository.findByIdForUpdate(versionId).ifPresent(entityManager::refresh);
        // A competing callback may have settled this round while this transaction waited.
        entityManager.refresh(audit);
        // A competing withdrawal may have deleted the task while this transaction waited; re-read it.
        entityManager.detach(task);
    }

    /** Called once by the callback that completed the version's current scan round. */
    public void onCurrentScanCompleted(Long versionId, String scanTaskId, SecurityVerdict verdict) {
        // Review status updates clear the persistence context; persist the audit/version first.
        entityManager.flush();
        Optional<ReviewTask> candidate = eligiblePendingTask(versionId);
        if (candidate.isEmpty()) {
            return;
        }
        ReviewTask task = candidate.get();
        Optional<String> rejection = verdict == SecurityVerdict.SAFE
                ? approvalRejection(task, versionId, scanTaskId)
                : Optional.of("SCAN_NOT_SAFE");
        if (rejection.isPresent()) {
            fallBack(task, rejection.get(), scanTaskId);
            return;
        }
        SkillVersion version = skillVersionRepository.findById(versionId).orElseThrow();
        Skill skill = skillRepository.findById(task.getSkillId()).orElseThrow();
        UUID grantId = task.getAutoPublicationGrantId();
        if (!reviewService.approveAutomatically(task, skill, version, scanTaskId)) {
            return;
        }
        auditLogService.record(null, AuditAction.TEAM_AUTO_PUBLICATION_APPROVE, "REVIEW_TASK", task.getId(),
                null, null, null, AuditDetail.builder()
                        .put("namespaceId", task.getNamespaceId())
                        .put("submittedBy", task.getSubmittedBy())
                        .put("skillId", task.getSkillId())
                        .put("skillVersionId", versionId)
                        .put("scanTaskId", scanTaskId)
                        .put("grantId", grantId.toString())
                        .put("decisionMethod", ReviewDecisionMethod.SYSTEM_AUTOMATIC.name())
                        .build());
        log.info("Team-only automatic publication approved [reviewTaskId={}, versionId={}, scanTaskId={}]",
                task.getId(), versionId, scanTaskId);
    }

    /** A failed, timed-out or unavailable current scan never approves; normal handling continues. */
    public void onCurrentScanFailed(Long versionId, String scanTaskId) {
        entityManager.flush();
        eligiblePendingTask(versionId).ifPresent(task -> fallBack(task, "SCAN_FAILED", scanTaskId));
    }

    /**
     * Plugin counterpart of {@link #lockForScanCompletion}: same order (namespace, container,
     * version) so grant revocation and lifecycle operations serialize the same way.
     */
    public void lockForPluginScanCompletion(Long versionId, SecurityAudit audit) {
        if (!pluginBranchEnabled()) {
            return;
        }
        Optional<ReviewTask> candidate = eligiblePendingPluginTask(versionId);
        if (candidate.isEmpty()) {
            return;
        }
        ReviewTask task = candidate.get();
        namespaceRepository.findLockedById(task.getNamespaceId()).ifPresent(entityManager::refresh);
        pluginRepository.findLockedById(task.getSubjectId()).ifPresent(entityManager::refresh);
        pluginVersionRepository.findByIdForUpdate(versionId).ifPresent(entityManager::refresh);
        // A competing callback may have settled this round while this transaction waited.
        entityManager.refresh(audit);
        entityManager.detach(task);
    }

    /** Called once by the callback that completed the plugin version's current scan round. */
    public void onCurrentPluginScanCompleted(Long versionId, String scanTaskId, SecurityVerdict verdict) {
        if (!pluginBranchEnabled()) {
            return;
        }
        // Review status updates clear the persistence context; persist the audit/version first.
        entityManager.flush();
        Optional<ReviewTask> candidate = eligiblePendingPluginTask(versionId);
        if (candidate.isEmpty()) {
            return;
        }
        ReviewTask task = candidate.get();
        Optional<String> rejection = verdict == SecurityVerdict.SAFE
                ? pluginApprovalRejection(task, versionId, scanTaskId)
                : Optional.of("SCAN_NOT_SAFE");
        if (rejection.isPresent()) {
            fallBack(task, rejection.get(), scanTaskId);
            return;
        }
        if (!pluginAutoPublication.approveAutomatically(task, versionId, scanTaskId)) {
            return;
        }
        auditLogService.record(null, AuditAction.TEAM_AUTO_PUBLICATION_APPROVE, "REVIEW_TASK", task.getId(),
                null, null, null, AuditDetail.builder()
                        .put("namespaceId", task.getNamespaceId())
                        .put("submittedBy", task.getSubmittedBy())
                        .put("subjectType", ReviewSubjectType.PLUGIN_VERSION.name())
                        .put("pluginId", task.getSubjectId())
                        .put("pluginVersionId", versionId)
                        .put("scanTaskId", scanTaskId)
                        .put("grantId", task.getAutoPublicationGrantId().toString())
                        .put("decisionMethod", ReviewDecisionMethod.SYSTEM_AUTOMATIC.name())
                        .build());
        log.info("Team-only automatic plugin publication approved "
                        + "[reviewTaskId={}, versionId={}, scanTaskId={}]",
                task.getId(), versionId, scanTaskId);
    }

    /**
     * Plugin counterpart of {@link #onCurrentScanFailed}. The version must actually have landed on
     * {@code SCAN_FAILED}: a round that failed for a version which was not scanning changed nothing,
     * so the pending task keeps its eligibility instead of being handed off.
     */
    public void onCurrentPluginScanFailed(Long versionId, String scanTaskId) {
        if (!pluginBranchEnabled()) {
            return;
        }
        entityManager.flush();
        Optional<ReviewTask> candidate = eligiblePendingPluginTask(versionId);
        if (candidate.isEmpty()) {
            return;
        }
        boolean currentAttemptFailed = pluginVersionRepository.findById(versionId)
                .filter(version -> version.getStatus() == PluginVersionStatus.SCAN_FAILED)
                .isPresent();
        if (!currentAttemptFailed) {
            return;
        }
        fallBack(candidate.get(), "SCAN_FAILED", scanTaskId);
    }

    private Optional<ReviewTask> eligiblePendingTask(Long versionId) {
        return reviewTaskRepository.findBySkillVersionIdAndStatus(versionId, ReviewTaskStatus.PENDING)
                .filter(task -> task.getAutoPublicationGrantId() != null);
    }

    private Optional<ReviewTask> eligiblePendingPluginTask(Long versionId) {
        return reviewTaskRepository.findBySubjectTypeAndSubjectVersionIdAndStatus(
                        ReviewSubjectType.PLUGIN_VERSION, versionId, ReviewTaskStatus.PENDING)
                .filter(task -> task.getAutoPublicationGrantId() != null);
    }

    private Optional<String> approvalRejection(ReviewTask task, Long versionId, String scanTaskId) {
        if (!task.hasActiveAutoPublicationEligibility()) {
            return Optional.of("ELIGIBILITY_CANCELLED");
        }
        if (task.getSubjectType() != ReviewSubjectType.SKILL_VERSION
                || task.getAvatarCandidateId() != null
                || task.isAvatarRemoval()
                || task.getRequestedVisibility() != null) {
            return Optional.of("OUT_OF_SCOPE");
        }
        Namespace namespace = namespaceRepository.findById(task.getNamespaceId()).orElse(null);
        if (!policy.isActiveTeam(namespace)) {
            return Optional.of("NAMESPACE_NOT_ACTIVE_TEAM");
        }
        Optional<UUID> currentGrant = policy.activeGrant(task.getNamespaceId(), task.getSubmittedBy());
        if (currentGrant.isEmpty() || !currentGrant.get().equals(task.getAutoPublicationGrantId())) {
            return Optional.of("GRANT_NOT_CURRENT");
        }
        if (userAccountRepository.findById(task.getSubmittedBy()).filter(UserAccount::isActive).isEmpty()) {
            return Optional.of("ACCOUNT_INACTIVE");
        }
        Skill skill = skillRepository.findById(task.getSkillId()).orElse(null);
        if (skill == null
                || skill.getStatus() != SkillStatus.ACTIVE
                || skill.isHidden()
                || skill.getVisibility() != SkillVisibility.NAMESPACE_ONLY
                || !task.getSubmittedBy().equals(skill.getOwnerId())) {
            return Optional.of("SKILL_NOT_ELIGIBLE");
        }
        if (reviewTaskRepository.existsBySkillIdAndRequestedVisibilityIsNotNullAndStatus(
                skill.getId(), ReviewTaskStatus.PENDING)) {
            return Optional.of("VISIBILITY_REQUEST_PENDING");
        }
        SkillVersion version = skillVersionRepository.findById(versionId).orElse(null);
        if (version == null
                || !Objects.equals(version.getSkillId(), skill.getId())
                || version.getStatus() != SkillVersionStatus.PENDING_REVIEW
                || version.getRequestedVisibility() != SkillVisibility.NAMESPACE_ONLY) {
            return Optional.of("VERSION_NOT_ELIGIBLE");
        }
        if (isSuperseded(task, skill, version)) {
            return Optional.of("SUPERSEDED");
        }
        if (!isCurrentSafeRound(versionId, scanTaskId)) {
            return Optional.of("SCAN_NOT_CURRENT_SAFE");
        }
        if (otherOwnerPublishedSameSlug(skill)) {
            return Optional.of("NAME_CONFLICT");
        }
        return Optional.empty();
    }

    /**
     * A newer submission or publication of the same Skill supersedes this task. Publishing it would
     * move the latest pointer back to older content.
     */
    private boolean isSuperseded(ReviewTask task, Skill skill, SkillVersion version) {
        boolean newerPendingTask = reviewTaskRepository.findBySkillIdAndStatus(skill.getId(), ReviewTaskStatus.PENDING)
                .stream()
                .anyMatch(other -> !other.getId().equals(task.getId()) && other.getId() > task.getId());
        if (newerPendingTask) {
            return true;
        }
        if (skill.getLatestVersionId() == null || skill.getLatestVersionId().equals(version.getId())) {
            return false;
        }
        return skillVersionRepository.findById(skill.getLatestVersionId())
                .filter(latest -> latest.getId() > version.getId())
                .isPresent();
    }

    private boolean isCurrentSafeRound(Long versionId, String scanTaskId) {
        return securityAuditRepository.findLatestActiveByVersionIdAndScannerType(versionId, ScannerType.SKILL_SCANNER)
                .filter(audit -> scanTaskId != null && scanTaskId.equals(audit.getTaskId()))
                .filter(audit -> audit.getScannedAt() != null)
                .filter(audit -> audit.getFailureReason() == null)
                .filter(audit -> audit.getVerdict() == SecurityVerdict.SAFE)
                .map(SecurityAudit::getIsSafe)
                .orElse(false);
    }

    private boolean otherOwnerPublishedSameSlug(Skill skill) {
        List<Skill> sameSlug = skillRepository.findByNamespaceIdAndSlug(skill.getNamespaceId(), skill.getSlug());
        return sameSlug.stream()
                .filter(other -> !other.getId().equals(skill.getId()))
                .anyMatch(other -> !skillVersionRepository
                        .findBySkillIdAndStatus(other.getId(), SkillVersionStatus.PUBLISHED)
                        .isEmpty());
    }

    /**
     * Plugin counterpart of {@link #approvalRejection}. Same reasons, same order, different
     * aggregation. The slug-conflict check has no analogue: {@code uq_plugin_namespace_slug} makes
     * two plugins of one namespace sharing a slug impossible.
     */
    private Optional<String> pluginApprovalRejection(ReviewTask task, Long versionId, String scanTaskId) {
        if (!task.hasActiveAutoPublicationEligibility()) {
            return Optional.of("ELIGIBILITY_CANCELLED");
        }
        if (task.getSubjectType() != ReviewSubjectType.PLUGIN_VERSION
                || task.getPluginRequestedVisibility() != null) {
            return Optional.of("OUT_OF_SCOPE");
        }
        Namespace namespace = namespaceRepository.findById(task.getNamespaceId()).orElse(null);
        if (!policy.isActiveTeam(namespace)) {
            return Optional.of("NAMESPACE_NOT_ACTIVE_TEAM");
        }
        Optional<UUID> currentGrant = policy.activeGrant(task.getNamespaceId(), task.getSubmittedBy());
        if (currentGrant.isEmpty() || !currentGrant.get().equals(task.getAutoPublicationGrantId())) {
            return Optional.of("GRANT_NOT_CURRENT");
        }
        if (userAccountRepository.findById(task.getSubmittedBy()).filter(UserAccount::isActive).isEmpty()) {
            return Optional.of("ACCOUNT_INACTIVE");
        }
        Plugin plugin = pluginRepository.findById(task.getSubjectId()).orElse(null);
        if (plugin == null
                || plugin.getStatus() != PluginStatus.ACTIVE
                || plugin.isHidden()
                || plugin.getVisibility() != PluginVisibility.NAMESPACE_ONLY
                || !task.getSubmittedBy().equals(plugin.getOwnerId())) {
            return Optional.of("PLUGIN_NOT_ELIGIBLE");
        }
        if (reviewTaskRepository.existsBySubjectIdAndPluginRequestedVisibilityIsNotNullAndStatus(
                plugin.getId(), ReviewTaskStatus.PENDING)) {
            return Optional.of("VISIBILITY_REQUEST_PENDING");
        }
        PluginVersion version = pluginVersionRepository.findById(versionId).orElse(null);
        if (version == null
                || !Objects.equals(version.getPluginId(), plugin.getId())
                || version.getStatus() != PluginVersionStatus.PENDING_REVIEW
                || version.getRequestedVisibility() != PluginVisibility.NAMESPACE_ONLY) {
            return Optional.of("VERSION_NOT_ELIGIBLE");
        }
        if (isPluginSuperseded(task, plugin, version)) {
            return Optional.of("SUPERSEDED");
        }
        if (!isCurrentSafePluginRound(versionId, scanTaskId)) {
            return Optional.of("SCAN_NOT_CURRENT_SAFE");
        }
        return Optional.empty();
    }

    /** A newer submission or publication of the same plugin supersedes this task. */
    private boolean isPluginSuperseded(ReviewTask task, Plugin plugin, PluginVersion version) {
        boolean newerPendingTask = reviewTaskRepository.findBySubjectTypeAndSubjectIdAndStatus(
                        ReviewSubjectType.PLUGIN_VERSION, plugin.getId(), ReviewTaskStatus.PENDING)
                .stream()
                .anyMatch(other -> !other.getId().equals(task.getId()) && other.getId() > task.getId());
        if (newerPendingTask) {
            return true;
        }
        if (plugin.getLatestVersionId() == null || plugin.getLatestVersionId().equals(version.getId())) {
            return false;
        }
        return pluginVersionRepository.findById(plugin.getLatestVersionId())
                .filter(latest -> latest.getId() > version.getId())
                .isPresent();
    }

    private boolean isCurrentSafePluginRound(Long versionId, String scanTaskId) {
        return securityAuditRepository.findLatestActiveByVersionIdAndSubjectTypeAndScannerType(
                        versionId, SecuritySubjectType.PLUGIN_VERSION, ScannerType.PLUGIN_SCANNER)
                .filter(audit -> scanTaskId != null && scanTaskId.equals(audit.getTaskId()))
                .filter(audit -> audit.getScannedAt() != null)
                .filter(audit -> audit.getFailureReason() == null)
                .filter(audit -> audit.getVerdict() == SecurityVerdict.SAFE)
                .map(SecurityAudit::getIsSafe)
                .orElse(false);
    }

    private void fallBack(ReviewTask task, String reason, String scanTaskId) {
        boolean firstHandoff = !task.isAutoPublicationCancelled() || !task.isManualReviewNotified();
        handoff.handOff(task);
        if (!firstHandoff) {
            return;
        }
        auditLogService.record(null, AuditAction.TEAM_AUTO_PUBLICATION_FALLBACK, "REVIEW_TASK", task.getId(),
                null, null, null, AuditDetail.builder()
                        .put("namespaceId", task.getNamespaceId())
                        .put("submittedBy", task.getSubmittedBy())
                        .put("subjectType", task.getSubjectType() == null
                                ? ReviewSubjectType.SKILL_VERSION.name()
                                : task.getSubjectType().name())
                        .put("skillVersionId", task.getSkillVersionId())
                        .put("subjectVersionId", task.getSubjectVersionId())
                        .put("scanTaskId", scanTaskId)
                        .put("grantId", task.getAutoPublicationGrantId().toString())
                        .put("reason", reason)
                        .build());
        log.info("Team-only automatic publication fell back to normal review [reviewTaskId={}, reason={}]",
                task.getId(), reason);
    }
}
