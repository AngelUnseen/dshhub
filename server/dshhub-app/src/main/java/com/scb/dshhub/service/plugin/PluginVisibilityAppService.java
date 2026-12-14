package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;

import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;

import com.scb.dshhub.domain.shared.exception.DomainConflictException;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;

import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.*;
import com.scb.dshhub.domain.plugin.*;
import com.scb.dshhub.domain.plugin.service.*;
import com.scb.dshhub.domain.review.*;
import com.scb.dshhub.domain.security.ScannerType;
import com.scb.dshhub.domain.security.SecurityAudit;
import com.scb.dshhub.domain.security.SecurityAuditRepository;
import com.scb.dshhub.domain.security.SecuritySubjectType;
import com.scb.dshhub.domain.shared.exception.*;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.repository.PluginVisibilityQueryRepository;
import com.scb.dshhub.service.AuditRequestContext;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Scope changes preserve the published package and require review when expanding access. */
@Service
@Transactional
public class PluginVisibilityAppService {
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entities;
    private final NamespaceRepository namespaces;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final ReviewTaskRepository reviews;
    private final PluginVisibilityQueryRepository pending;
    private final SecurityAuditRepository audits;
    private final PluginIndexService index;
    private final AuditLogService audit;
    private final RequestIdAccessor requestId;
    private final Clock clock;
    public PluginVisibilityAppService(NamespaceRepository namespaces, PluginRepository plugins,
                                      PluginVersionRepository versions, ReviewTaskRepository reviews, PluginVisibilityQueryRepository pending,
                                      SecurityAuditRepository audits,
                                      PluginIndexService index, AuditLogService audit,
                                      RequestIdAccessor requestId, Clock clock) {
        this.namespaces = namespaces; this.plugins = plugins; this.versions = versions;
        this.reviews = reviews; this.pending = pending;
        this.audits = audits;
        this.index = index; this.audit = audit; this.requestId = requestId; this.clock = clock;
    }
    public record VisibilityResponse(PluginVisibility visibility, PluginVisibility requestedVisibility, Long reviewTaskId) {}
    public VisibilityResponse state(String namespace, String slug, String userId,
            Map<Long, NamespaceRole> namespaceRoles, Set<String> platformRoles) {
        Plugin plugin = load(namespace, slug, userId, namespaceRoles, platformRoles);
        return response(plugin);
    }
    public VisibilityResponse change(String namespace, String slug, PluginVisibility target, String reason,
            String userId, Map<Long, NamespaceRole> namespaceRoles, Set<String> platformRoles,
            AuditRequestContext context) {
        Plugin plugin = load(namespace, slug, userId, namespaceRoles, platformRoles);
        if (entities != null) entities.refresh(plugin);
        PluginVersion version = assertActive(plugin);
        if (target == null || target == plugin.getVisibility()) throw new DomainBadRequestException("plugin.visibility.unchanged");
        if (pending.hasPendingWork(plugin)) throw new DomainConflictException("plugin.visibility.pending");
        if (target.ordinal() > plugin.getVisibility().ordinal()) {
            apply(plugin, target, userId, reason, context);
            return response(plugin);
        }
        // 与技能侧同一条衔接：可见性变更单绑定"最近一次扫描任务"，审批时凭 taskId 回查审计。
        ReviewTask task = ReviewTask.forPluginVisibility(plugin, version, target, userId);
        audits.findLatestActiveByVersionIdAndSubjectTypeAndScannerType(version.getId(),
                        SecuritySubjectType.PLUGIN_VERSION, ScannerType.PLUGIN_SCANNER)
                .map(SecurityAudit::getTaskId)
                .ifPresent(task::setVisibilityScanTaskId);
        reviews.save(task);
        record(plugin, userId, AuditAction.PLUGIN_VISIBILITY_SUBMITTED, target, reason, context, task.getId());
        return new VisibilityResponse(plugin.getVisibility(), target, task.getId());
    }
    public VisibilityResponse withdraw(String namespace, String slug, String userId,
            Map<Long, NamespaceRole> namespaceRoles, Set<String> platformRoles, AuditRequestContext context) {
        Plugin plugin = load(namespace, slug, userId, namespaceRoles, platformRoles);
        ReviewTask task = pending.pending(plugin.getId()).orElseThrow(() -> new DomainConflictException("review.not_pending"));
        if (!Objects.equals(task.getSubmittedBy(), userId)) throw new DomainForbiddenException("review.withdraw.not_submitter");
        task.setStatus(ReviewTaskStatus.SUPERSEDED);
        task.setReviewedBy(userId); task.setReviewedAt(clock.instant());
        task.setReviewComment("WITHDRAWN"); reviews.save(task);
        record(plugin, userId, AuditAction.PLUGIN_VISIBILITY_WITHDRAWN, task.getPluginRequestedVisibility(), null, context, task.getId());
        return response(plugin);
    }

    public VisibilityResponse withdrawTask(ReviewTask task, String userId,
            Map<Long, NamespaceRole> namespaceRoles, Set<String> platformRoles, AuditRequestContext context) {
        Plugin plugin = plugins.findLockedById(task.getSubjectId())
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        Namespace namespace = namespaces.findById(plugin.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", plugin.getNamespaceId()));
        if (task.getPluginRequestedVisibility() == null
                || !Objects.equals(task.getNamespaceId(), plugin.getNamespaceId())
                || pending.pending(plugin.getId()).filter(current -> Objects.equals(current.getId(), task.getId())).isEmpty()) {
            throw new DomainConflictException("review.not_pending");
        }
        return withdraw(namespace.getSlug(), plugin.getSlug(), userId, namespaceRoles, platformRoles, context);
    }
    public void approve(ReviewTask task, String actor, AuditRequestContext context) {
        Plugin plugin = plugins.findLockedById(task.getSubjectId()).orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        if (entities != null) entities.refresh(plugin);
        PluginVersion version = assertActive(plugin);
        if (!Objects.equals(version.getId(), task.getSubjectVersionId()) || plugin.getVisibility() != task.getPluginPreviousVisibility())
            throw new DomainConflictException("plugin.visibility.stale");
        if (!Objects.equals(task.getNamespaceId(), plugin.getNamespaceId()) || !Objects.equals(version.getPluginId(), plugin.getId()))
            throw new DomainConflictException("plugin.visibility.stale");
        if (pending.hasPendingContent(plugin)) throw new DomainConflictException("plugin.visibility.pending");
        if (!hasSafeScan(task, version)) throw new DomainConflictException("plugin.visibility.scanIncomplete");
        apply(plugin, task.getPluginRequestedVisibility(), actor, null, context, task.getId());
    }
    /** 与技能侧 {@code SkillVisibilityService#safeScan} 同一判定：扫过、未失败、结论为安全。 */
    private boolean hasSafeScan(ReviewTask task, PluginVersion version) {
        if (task.getVisibilityScanTaskId() == null) {
            return false;
        }
        return audits.findLatestActiveByVersionIdAndSubjectTypeAndScannerType(version.getId(),
                        SecuritySubjectType.PLUGIN_VERSION, ScannerType.PLUGIN_SCANNER)
                .filter(audit -> task.getVisibilityScanTaskId().equals(audit.getTaskId()))
                .filter(audit -> audit.getScannedAt() != null
                        && audit.getFailureReason() == null
                        && Boolean.TRUE.equals(audit.getIsSafe()))
                .isPresent();
    }

    private Plugin load(String namespace, String slug, String userId,
            Map<Long, NamespaceRole> namespaceRoles, Set<String> platformRoles) {
        Long ns = namespaces.findBySlug(namespace).map(Namespace::getId).orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        Plugin plugin = plugins.findByNamespaceIdAndSlug(ns, slug)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        if (entities != null) entities.refresh(plugin);
        if (!PluginLabelService.canManage(plugin, userId, namespaceRoles, platformRoles))
            throw new DomainForbiddenException("plugin.visibility.noPermission");
        return plugin;
    }
    private PluginVersion assertActive(Plugin plugin) {
        Namespace ns = namespaces.findById(plugin.getNamespaceId()).orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        if (ns.getStatus() != NamespaceStatus.ACTIVE || plugin.getStatus() != PluginStatus.ACTIVE || plugin.isHidden() || plugin.getLatestVersionId() == null)
            throw new DomainBadRequestException("plugin.visibility.notPublished");
        return versions.findById(plugin.getLatestVersionId()).filter(v -> v.getStatus() == PluginVersionStatus.PUBLISHED)
                .orElseThrow(() -> new DomainBadRequestException("plugin.visibility.notPublished"));
    }
    private VisibilityResponse response(Plugin plugin) {
        return pending.pending(plugin.getId()).map(task -> new VisibilityResponse(plugin.getVisibility(), task.getPluginRequestedVisibility(), task.getId()))
                .orElseGet(() -> new VisibilityResponse(plugin.getVisibility(), null, null));
    }
    private void apply(Plugin plugin, PluginVisibility target, String actor, String reason, AuditRequestContext context) {
        apply(plugin, target, actor, reason, context, null);
    }
    private void apply(Plugin plugin, PluginVisibility target, String actor, String reason, AuditRequestContext context, Long taskId) {
        record(plugin, actor, AuditAction.PLUGIN_VISIBILITY_CHANGED, target, reason, context, taskId);
        plugin.changeVisibility(target, actor, clock.instant()); plugins.save(plugin); index.rebuild();
    }
    private void record(Plugin plugin, String actor, AuditAction action, PluginVisibility target, String reason, AuditRequestContext context) {
        record(plugin, actor, action, target, reason, context, null);
    }
    private void record(Plugin plugin, String actor, AuditAction action, PluginVisibility target, String reason, AuditRequestContext context, Long taskId) {
        var detailBuilder = AuditDetail.builder().put("previous", plugin.getVisibility()).put("requested", target).put("reasonCode", reason);
        if (taskId != null) detailBuilder.put("reviewTaskId", taskId);
        String detail = detailBuilder.build();
        audit.record(actor, action, "PLUGIN", plugin.getId(), requestId.current(), context == null ? null : context.clientIp(),
                context == null ? null : context.userAgent(), detail);
    }
}
