package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;

import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;


import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginPublicationTask;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.review.PluginAutoPublicationPort;
import com.scb.dshhub.domain.review.ReviewDecisionMethod;
import com.scb.dshhub.domain.review.ReviewPermissionChecker;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.review.ReviewTaskStatus;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Human and system decisions for plugin review tasks.
 *
 * <p>Approval releases the version the same way for both callers: the visibility requested at
 * acceptance is written back to the container, and the version either goes straight to
 * {@code PUBLISHED} (npm/git already live at the source) or enters the internal publication queue.
 * Implemented {@link PluginAutoPublicationPort} so the shared team-only automatic publication
 * decision can trigger exactly that release without human involvement.
 */
@Service
public class PluginReviewDecisionService implements PluginAutoPublicationPort {

    private final PluginVisibilityAppService visibility;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginPublicationTaskRepository publicationTasks;
    private final PluginIndexService index;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final ObjectMapper mapper;
    private final NamespaceRepository namespaces;
    private final ReviewPermissionChecker reviewPermissionChecker;
    private final PluginAvatarUploadService avatarUploads;
    private final ReviewTaskRepository reviewTasks;

    public PluginReviewDecisionService(PluginRepository plugins, PluginVersionRepository versions,
            PluginPublicationTaskRepository publicationTasks,
            PluginIndexService index, AuditLogService audit, RequestIdAccessor requestIds, ObjectMapper mapper,
            NamespaceRepository namespaces, ReviewPermissionChecker reviewPermissionChecker, PluginVisibilityAppService visibility,
            PluginAvatarUploadService avatarUploads, ReviewTaskRepository reviewTasks) {
        this.visibility = visibility;
        this.plugins = plugins;
        this.versions = versions;
        this.publicationTasks = publicationTasks;
        this.index = index;
        this.audit = audit;
        this.requestIds = requestIds;
        this.mapper = mapper;
        this.namespaces = namespaces;
        this.reviewPermissionChecker = reviewPermissionChecker;
        this.avatarUploads = avatarUploads;
        this.reviewTasks = reviewTasks;
    }

    @Transactional
    public ReviewTask decide(ReviewTask task, boolean approve, String comment, String userId,
            Map<Long, NamespaceRole> roles, Set<String> platformRoles, AuditRequestContext context) {
        if (task.getSubjectType() != ReviewSubjectType.PLUGIN_VERSION) {
            throw new DomainBadRequestException("review.unsupported_subject");
        }
        var namespace = namespaces.findById(task.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", task.getNamespaceId()));
        if (!reviewPermissionChecker.canReview(task, userId, namespace.getType(), roles, platformRoles)) {
            throw new DomainForbiddenException("plugin.error.noPermission", "PLUGIN_AUTH_NO_PERMISSION", Map.of());
        }
        if (task.getStatus() != ReviewTaskStatus.PENDING) {
            throw new DomainBadRequestException("review.not_pending", task.getId());
        }
        if (!approve && (comment == null || comment.isBlank())) {
            throw new DomainBadRequestException("review.batch.reasonRequired");
        }
        if (task.getPluginRequestedVisibility() != null) {
            if (approve) visibility.approve(task, userId, context);
            task.setStatus(approve ? ReviewTaskStatus.APPROVED : ReviewTaskStatus.REJECTED);
            task.setReviewedAt(Instant.now()); task.setReviewedBy(userId); task.setReviewComment(comment);
            task.recordDecision(ReviewDecisionMethod.HUMAN, null);
            record(task, userId, approve ? AuditAction.PLUGIN_VISIBILITY_APPROVED : AuditAction.PLUGIN_VISIBILITY_REJECTED, comment, context);
            return task;
        }
        PluginVersion version = version(task);
        Plugin plugin = plugins.findLockedById(task.getSubjectId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
        if (approve && plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("plugin.error.versionNotReviewable", "PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE", Map.of());
        }
        if (!task.getNamespaceId().equals(plugin.getNamespaceId())
                || !plugin.getId().equals(version.getPluginId())) {
            throw new DomainBadRequestException("review.unsupported_subject");
        }

        // The managed review task carries a JPA version. A concurrent decision rolls back
        // all writes in this transaction, including the audit record and index change.
        Instant now = Instant.now();
        task.setStatus(approve ? ReviewTaskStatus.APPROVED : ReviewTaskStatus.REJECTED);
        task.setReviewedAt(now);
        task.setReviewedBy(userId);
        task.setReviewComment(comment);
        task.recordDecision(ReviewDecisionMethod.HUMAN, null);
        record(task, userId, approve ? AuditAction.PLUGIN_VERSION_REVIEW_APPROVED : AuditAction.PLUGIN_VERSION_REVIEW_REJECTED, comment, context);

        if (!approve) {
            version.reject("PLUGIN_REVIEW_REJECTED");
            versions.save(version);
        } else {
            releaseApproved(plugin, version, now, userId, task, context);
        }
        return task;
    }

    /**
     * System approval after a settled safe scan round: the shared team-only automatic publication
     * decision has already checked eligibility, so this only has to win the optimistic transition
     * and release the version. Mirrors {@code ReviewService#approveAutomatically}: conditional status
     * update first, then decision recording, then the side effects of an approval.
     *
     * <p>A competing human decision makes the conditional update miss; nothing is written and the
     * caller keeps the task in the queue.
     */
    @Transactional
    @Override
    public boolean approveAutomatically(ReviewTask task, Long versionId, String scanTaskId) {
        if (task.getStatus() != ReviewTaskStatus.PENDING) {
            return false;
        }
        PluginVersion pending = versions.findById(versionId)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
        if (pending.getStatus() != PluginVersionStatus.PENDING_REVIEW) {
            return false;
        }
        int updated = reviewTasks.updateStatusWithVersion(
                task.getId(), ReviewTaskStatus.APPROVED, null, null, task.getVersion());
        if (updated == 0) {
            return false;
        }
        reviewTasks.recordDecision(task.getId(), ReviewDecisionMethod.SYSTEM_AUTOMATIC, scanTaskId);
        task.setStatus(ReviewTaskStatus.APPROVED);
        task.setReviewedAt(Instant.now());
        task.recordDecision(ReviewDecisionMethod.SYSTEM_AUTOMATIC, scanTaskId);

        // The conditional update clears the persistence context, so re-read the version it fenced.
        PluginVersion version = versions.findById(versionId)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
        Plugin plugin = plugins.findLockedById(task.getSubjectId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
        if (!task.getNamespaceId().equals(plugin.getNamespaceId())
                || !plugin.getId().equals(version.getPluginId())) {
            throw new DomainBadRequestException("review.unsupported_subject");
        }
        record(task, "system", AuditAction.PLUGIN_VERSION_REVIEW_APPROVED, null, null);
        releaseApproved(plugin, version, Instant.now(), "system", task, null);
        return true;
    }

    /**
     * The approval side effects, shared by human and system decisions: the version's requested
     * visibility goes back to the container, then the version is either listed immediately or
     * queued for internal publication. The container is saved before the version so the pointer and
     * the status land in one flush.
     */
    private void releaseApproved(Plugin plugin, PluginVersion version, Instant now, String actor,
                                 ReviewTask task, AuditRequestContext context) {
        // 与技能侧 ReviewService 一致：审核通过即把版本请求的可见范围写回容器，
        // 不等代发完成——范围是审批结论，不是上架结果。
        if (version.getRequestedVisibility() != null) {
            plugin.setVisibility(version.getRequestedVisibility());
        }
        if (!version.getSubmissionSource().requiresPublication()) {
            // 只有 npm 来源本来就在源上，审核通过即可上架；其余来源都要先由平台代发。
            version.markPublished(now);
            plugin.pointToLatestVersion(version.getId());
            // 审核通过即上架的那一支也要生效头像：与队列代发完成走同一实现。
            avatarUploads.activate(version, plugin);
            plugins.save(plugin);
            index.rebuild();
            record(task, actor, AuditAction.PLUGIN_VERSION_LISTED, null, context);
        } else {
            // 审核通过与内部代发任务同一事务登记：提交后由任务 worker 领走。
            version.queueInternalPublication();
            plugins.save(plugin);
            publicationTasks.save(new PluginPublicationTask(version.getId(), now));
        }
        // One write per path: the status transition is persisted here, whichever branch ran.
        versions.save(version);
    }

    private PluginVersion version(ReviewTask task) {
        return versions.findById(task.getSubjectVersionId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
    }

    private void record(ReviewTask task, String userId, AuditAction action, String comment, AuditRequestContext context) {
        try {
            String detail = mapper.writeValueAsString(Map.of(
                    "selfReview", task.getSubmittedBy().equals(userId),
                    "reason", comment == null ? "" : comment,
                    "reviewTaskId", task.getId(),
                    "pluginVersionId", task.getSubjectVersionId()));
            audit.record(userId, action, "PLUGIN_VERSION", task.getSubjectVersionId(), requestIds.current(),
                    context == null ? null : context.clientIp(), context == null ? null : context.userAgent(), detail);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot serialize plugin review audit", exception);
        }
    }
}
