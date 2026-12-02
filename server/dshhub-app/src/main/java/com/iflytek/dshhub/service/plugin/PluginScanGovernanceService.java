package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.governance.GovernanceNotificationService;
import com.iflytek.dshhub.domain.plugin.*;
import com.iflytek.dshhub.domain.shared.exception.DomainConflictException;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Set;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PluginScanGovernanceService {
    private final JdbcTemplate jdbc;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginSubmissionRepository submissions;
    private final PluginScanReportRepository reports;
    private final PluginScanWaiverRepository waivers;
    private final PluginIndexService index;
    private final GovernanceNotificationService notifications;
    private final AuditLogService audit;
    private final RequestIdAccessor requestId;
    private final ObjectMapper json;
    private final Clock clock;

    public PluginScanGovernanceService(JdbcTemplate jdbc, PluginRepository plugins, PluginVersionRepository versions,
                                       PluginSubmissionRepository submissions, PluginScanReportRepository reports,
                                       PluginScanWaiverRepository waivers, PluginIndexService index,
                                       GovernanceNotificationService notifications, AuditLogService audit,
                                       RequestIdAccessor requestId, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.plugins = plugins;
        this.versions = versions;
        this.submissions = submissions;
        this.reports = reports;
        this.waivers = waivers;
        this.index = index;
        this.notifications = notifications;
        this.audit = audit;
        this.requestId = requestId;
        this.json = json;
        this.clock = clock;
    }

    public record WaiverResult(boolean waived, List<String> affectedVersions, boolean notificationsSent) {}

    public record ScanGovernanceSummary(Long submissionId, Long reportId, String packageName, String version,
                                        String verdict, String toolVersion, boolean waived, String waiverReason,
                                        boolean waiverRevoked) {}

    @Transactional(readOnly = true)
    public ScanGovernanceSummary summary(long submissionId, String userId, Set<Long> memberNamespaces,
                                          Set<String> platformRoles) {
        PluginSubmission submission = submissions.findById(submissionId).orElseThrow(PluginScanGovernanceService::notFound);
        if (!PluginScanReportAccessPolicy.canRead(submission.getNamespaceId(), submission.getSubmittedBy(),
                userId, memberNamespaces, platformRoles)) {
            throw new DomainForbiddenException("error.forbidden");
        }
        Long reportId = submission.getPluginVersionId() == null ? submission.getScanReportId()
                : versions.findById(submission.getPluginVersionId()).map(PluginVersion::getScanReportId)
                        .orElse(submission.getScanReportId());
        PluginScanReport report = reportId == null ? null : reports.findById(reportId).orElse(null);
        return summarize(submission, report);
    }

    @Transactional(readOnly = true)
    public List<ScanGovernanceSummary> latestRed(PluginGovernanceService.Actor actor, Long beforeReportId) {
        if (!actor.platformAdmin()) {
            throw new DomainForbiddenException("error.forbidden");
        }
        return jdbc.queryForList("""
                SELECT r.id FROM plugin_scan_report r JOIN plugin_submission s ON s.id = r.plugin_submission_id
                LEFT JOIN plugin_version v ON v.id = r.plugin_version_id
                WHERE r.verdict = 'red' AND r.id < ?
                  AND (v.scan_report_id = r.id OR (s.scan_report_id = r.id AND s.status = 'SCAN_RED'))
                ORDER BY r.id DESC LIMIT 50
                """, Long.class, beforeReportId == null ? Long.MAX_VALUE : beforeReportId).stream()
                .map(reports::findById).flatMap(java.util.Optional::stream)
                .map(report -> submissions.findById(report.getPluginSubmissionId())
                        .map(submission -> summarize(submission, report)))
                .flatMap(java.util.Optional::stream)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ScanGovernanceSummary> ownRed(String userId, Long beforeReportId) {
        return jdbc.queryForList("""
                SELECT r.id FROM plugin_scan_report r JOIN plugin_submission s ON s.id = r.plugin_submission_id
                LEFT JOIN plugin_version v ON v.id = s.plugin_version_id
                WHERE s.submitted_by = ? AND coalesce(v.scan_report_id, s.scan_report_id) = r.id
                  AND r.verdict = 'red' AND r.id < ?
                ORDER BY r.id DESC LIMIT 50
                """, Long.class, userId, beforeReportId == null ? Long.MAX_VALUE : beforeReportId).stream()
                .map(reports::findById).flatMap(java.util.Optional::stream)
                .map(report -> submissions.findById(report.getPluginSubmissionId())
                        .map(submission -> summarize(submission, report)))
                .flatMap(java.util.Optional::stream)
                .toList();
    }

    private ScanGovernanceSummary summarize(PluginSubmission submission, PluginScanReport report) {
        PluginScanWaiver waiver = report == null || report.getFingerprint() == null ? null
                : waivers.findByFingerprint(submission.getPackageName(), submission.getVersion(), report.getFingerprint())
                        .orElse(null);
        boolean effective = waiver != null && waiver.isEffective();
        return new ScanGovernanceSummary(submission.getId(), report == null ? null : report.getId(),
                submission.getPackageName(), submission.getVersion(),
                report == null || report.getVerdict() == null ? null : report.getVerdict().dbValue(),
                report == null ? null : report.getToolVersion(), effective,
                effective ? waiver.getWaiveReason() : null, waiver != null && !effective);
    }

    @Transactional
    public WaiverResult changeWaiver(long reportId, boolean grant, String reason,
                                      PluginGovernanceService.Actor actor, AuditRequestContext request) {
        if (!actor.platformAdmin()) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (reason == null || reason.length() < 4 || reason.length() > 1000) {
            throw new DomainBadRequestException("plugin.error.scanWaiverReason");
        }
        PluginScanReport report = reports.findById(reportId).orElseThrow(PluginScanGovernanceService::notFound);
        if (report.getVerdict() != PluginScanVerdict.RED || report.getFingerprint() == null
                || report.getFingerprint().isBlank()) {
            throw new DomainConflictException("plugin.error.scanWaiverUnavailable");
        }
        PluginSubmission coordinate = submissions.findById(report.getPluginSubmissionId())
                .orElseThrow(PluginScanGovernanceService::notFound);
        waivers.lockCoordinate(coordinate.getPackageName(), coordinate.getVersion());
        PluginSubmission submission = submissions.findLockedById(report.getPluginSubmissionId())
                .orElseThrow(PluginScanGovernanceService::notFound);
        Plugin plugin = plugins.findLockedActiveByPackageName(submission.getPackageName()).orElse(null);
        String userId = actor.identity().id();
        String fingerprint = report.getFingerprint();
        PluginScanWaiver waiver = waivers.findByFingerprint(submission.getPackageName(), submission.getVersion(),
                fingerprint).orElse(null);
        if (!grant && (waiver == null || !waiver.isEffective())) {
            return new WaiverResult(false, List.of(), false);
        }
        if (grant && waiver != null) {
            if (!waiver.isEffective()) {
                throw new DomainConflictException("plugin.error.scanWaiverUnavailable");
            }
            return new WaiverResult(true, List.of(), false);
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("reportId", reportId);
        detail.put("version", submission.getVersion());
        detail.put("fingerprint", fingerprint);
        detail.put("reason", reason);
        detail.put("redLineCodes", report.getRedLineCodes());
        List<String> affected = List.of();
        boolean notifyFailed = false;
        if (grant) {
            waiver = new PluginScanWaiver(submission.getPackageName(), submission.getVersion(), fingerprint,
                    submission.getId(), userId, reason);
            waiver.setRedLineCodes(report.getRedLineCodes());
            waivers.save(waiver);
            if (plugin != null) {
                versions.findByPluginIdAndVersion(plugin.getId(), submission.getVersion())
                        .filter(version -> version.getScanVerdict() == PluginScanVerdict.RED)
                        .filter(version -> reports.findById(version.getScanReportId())
                                .filter(current -> fingerprint.equals(current.getFingerprint())).isPresent())
                        .ifPresent(version -> {
                            version.markWaivedRed();
                            versions.save(version);
                        });
            }
            if (submission.getStatus() == PluginSubmissionStatus.SCAN_RED
                    && Objects.equals(submission.getScanReportId(), reportId)) {
                boolean superseded = submissions.findActiveByPackageNameAndVersion(submission.getPackageName(),
                        submission.getVersion()).isPresent()
                        || submissions.findListedByPackageNameAndVersion(submission.getPackageName(),
                        submission.getVersion()).isPresent();
                if (superseded) {
                    submission.toCanceled("PLUGIN_WAIVER_APPLIED");
                } else {
                    submission.requeueAfterWaiver(clock.instant());
                }
                submissions.save(submission);
            }
        } else {
            waiver.revoke(userId);
            waivers.save(waiver);
            if (plugin != null) {
                PluginVersion version = versions.findByPluginIdAndVersion(plugin.getId(), submission.getVersion())
                        .orElse(null);
                if (version != null && version.getScanVerdict() == PluginScanVerdict.RED
                        && reports.findById(version.getScanReportId())
                        .filter(current -> fingerprint.equals(current.getFingerprint())).isPresent()) {
                    version.clearScanWaiver();
                    versions.save(version);
                    if (plugin.getStatus() == PluginStatus.LISTED && version.getStatus() == PluginVersionStatus.LISTED) {
                        plugin.hide(userId, "SCAN_WAIVER_REVOKED");
                        plugins.save(plugin);
                        index.markDirty();
                        affected = List.of(version.getVersion());
                        detail.put("newVerdict", "red");
                        detail.put("affectedVersions", affected);
                        detail.put("reviewer", waiver.getWaivedBy());
                        detail.put("reportId", version.getScanReportId());
                        detail.put("reportUrl", "/api/v1/plugins/scan-reports/" + version.getScanReportId());
                        detail.put("submissionUrl", "/api/v1/plugins/submissions/" + submission.getId());
                        var recipients = new LinkedHashSet<>(List.of(version.getCreatedBy(), waiver.getWaivedBy()));
                        for (String recipient : recipients) {
                            boolean sent = notifications.notifyUserBestEffort(recipient, "PLUGIN_WAIVER_REVOKED",
                                    "PLUGIN_VERSION", version.getId(), "Plugin scan waiver revoked",
                                    json.valueToTree(detail).toString());
                            notifyFailed |= !sent;
                        }
                        detail.put("notifyFailed", notifyFailed);
                    }
                }
            }
        }
        detail.put("at", clock.instant().toString());
        audit.record(userId, grant ? "PLUGIN_WAIVER_GRANTED" : "PLUGIN_WAIVER_REVOKED", "PLUGIN_SCAN_REPORT",
                reportId, requestId.current(), request.clientIp(), request.userAgent(), json.valueToTree(detail).toString());
        return new WaiverResult(grant, affected, !affected.isEmpty() && !notifyFailed);
    }

    private static DomainNotFoundException notFound() {
        return new DomainNotFoundException("error.notFound");
    }
}
