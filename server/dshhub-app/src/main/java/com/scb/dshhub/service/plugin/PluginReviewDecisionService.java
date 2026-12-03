package com.scb.dshhub.service.plugin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.review.ReviewDecisionMethod;
import com.scb.dshhub.domain.review.ReviewPermissionChecker;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskStatus;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.ReviewTaskResponse.PluginVersionReview;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PluginReviewDecisionService {

    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginScanReportRepository reports;
    private final PluginSubmitRepository submissions;
    private final PluginIndexService index;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final ObjectMapper mapper;
    private final NamespaceRepository namespaces;
    private final ReviewPermissionChecker reviewPermissionChecker;

    public PluginReviewDecisionService(PluginRepository plugins, PluginVersionRepository versions,
            PluginScanReportRepository reports, PluginSubmitRepository submissions,
            PluginIndexService index, AuditLogService audit, RequestIdAccessor requestIds, ObjectMapper mapper,
            NamespaceRepository namespaces, ReviewPermissionChecker reviewPermissionChecker) {
        this.plugins = plugins;
        this.versions = versions;
        this.reports = reports;
        this.submissions = submissions;
        this.index = index;
        this.audit = audit;
        this.requestIds = requestIds;
        this.mapper = mapper;
        this.namespaces = namespaces;
        this.reviewPermissionChecker = reviewPermissionChecker;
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
            throw new PluginApiException("PLUGIN_AUTH_NO_PERMISSION", "plugin.error.noPermission");
        }
        if (task.getStatus() != ReviewTaskStatus.PENDING) {
            throw new DomainBadRequestException("review.not_pending", task.getId());
        }
        if (!approve && (comment == null || comment.isBlank())) {
            throw new DomainBadRequestException("review.batch.reasonRequired");
        }
        PluginVersion version = version(task);
        Plugin plugin = plugins.findLockedById(task.getSubjectId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
        if (approve && (plugin.getStatus() == PluginStatus.BLOCKED || plugin.getStatus() == PluginStatus.REMOVED)) {
            throw new PluginApiException("PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE", "plugin.error.versionNotReviewable");
        }
        PluginSubmit submission = submissions.findById(report(version).getPluginSubmissionId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
        if (!task.getNamespaceId().equals(plugin.getNamespaceId())
                || !plugin.getId().equals(version.getPluginId())
                || !version.getId().equals(submission.getPluginVersionId())) {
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
        record(task, userId, approve ? "PLUGIN_REVIEW_APPROVED" : "PLUGIN_VERSION_REJECTED", comment, context);

        if (!approve) {
            version.reject("PLUGIN_REVIEW_REJECTED");
            submission.toReviewRejected("PLUGIN_REVIEW_REJECTED");
        } else if (submission.getSource() == PluginSubmitSource.NPM
                || submission.getSource() == PluginSubmitSource.GIT) {
            version.markListed(now.toEpochMilli());
            if (plugin.getStatus() == PluginStatus.DRAFT || plugin.getStatus() == PluginStatus.PENDING) {
                plugin.markListed(version.getId());
            }
            plugin.pointToLatestVersion(version.getId(), version.getScanVerdict());
            plugins.save(plugin);
            submission.toPublished(plugin.getId(), version.getId());
            index.markDirty();
            record(task, userId, "PLUGIN_VERSION_LISTED", null, context);
        } else {
            version.markApproved(userId);
        }
        versions.save(version);
        submissions.save(submission);
        return task;
    }

    public PluginVersionReview detail(ReviewTask task) {
        PluginVersion version = version(task);
        PluginScanReport report = report(version);
        return new PluginVersionReview(plugin(task).getPackageName(), version.getVersion(),
                version.getSha512(),
                report.getFingerprint(), report.getToolVersion(), report.getCreatedAt(),
                report.getVerdict().dbValue(), summary(report.getCapabilities()), summary(report.getRedLineCodes()),
                report.getPluginSubmissionId(), report.getReport(), report.isReportTruncated());
    }

    private PluginVersion version(ReviewTask task) {
        return versions.findById(task.getSubjectVersionId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
    }

    private Plugin plugin(ReviewTask task) {
        return plugins.findById(task.getSubjectId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
    }

    private PluginScanReport report(PluginVersion version) {
        return reports.findById(version.getScanReportId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", version.getId()));
    }

    private List<String> summary(String json) {
        List<String> values = new ArrayList<>();
        try {
            for (var item : mapper.readTree(json)) {
                if (item.isTextual()) {
                    values.add(item.asText());
                } else if (item.path("code").isTextual()) {
                    values.add(item.path("code").asText());
                } else if (item.path("name").isTextual()) {
                    values.add(item.path("name").asText());
                }
            }
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Invalid stored scan summary", exception);
        }
        return values;
    }

    private void record(ReviewTask task, String userId, String action, String comment, AuditRequestContext context) {
        try {
            String detail = mapper.writeValueAsString(Map.of(
                    "selfReview", task.getSubmittedBy().equals(userId),
                    "reason", comment == null ? "" : comment,
                    "pluginVersionId", task.getSubjectVersionId()));
            audit.record(userId, action, "REVIEW_TASK", task.getId(), requestIds.current(),
                    context == null ? null : context.clientIp(), context == null ? null : context.userAgent(), detail);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot serialize plugin review audit", exception);
        }
    }
}
