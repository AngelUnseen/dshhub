package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.plugin.*;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PluginRescanService {
    private static final Logger log = LoggerFactory.getLogger(PluginRescanService.class);

    private final JdbcTemplate jdbc;
    private final NamespaceRepository namespaces;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginSubmissionRepository submissions;
    private final PluginScanReportRepository reports;
    private final PluginScanWaiverRepository waivers;
    private final PluginSubmissionStateService state;
    private final PluginIndexService index;
    private final AuditLogService audit;
    private final RequestIdAccessor requestId;
    private final ObjectMapper json;
    private final Counter driftAlerts;

    public PluginRescanService(JdbcTemplate jdbc, NamespaceRepository namespaces, PluginRepository plugins,
            PluginVersionRepository versions, PluginSubmissionRepository submissions,
            PluginScanReportRepository reports, PluginScanWaiverRepository waivers,
            PluginSubmissionStateService state, PluginIndexService index, AuditLogService audit,
            RequestIdAccessor requestId, ObjectMapper json, MeterRegistry meterRegistry) {
        this.jdbc = jdbc;
        this.namespaces = namespaces;
        this.plugins = plugins;
        this.versions = versions;
        this.submissions = submissions;
        this.reports = reports;
        this.waivers = waivers;
        this.state = state;
        this.index = index;
        this.audit = audit;
        this.requestId = requestId;
        this.json = json;
        this.driftAlerts = meterRegistry.counter("plugin.scan.drift.red");
    }

    public static final class RescanLimitExceeded extends RuntimeException {}

    public record Job(long id, long versionId, String actor, String targetToolVersion, String claimToken, int attemptCount) {}
    public record Artifact(PluginVersion version, PluginSubmission submission) {}

    @Transactional
    public void request(String namespace, String slug, String number, PluginGovernanceService.Actor actor,
                        AuditRequestContext request) {
        Long namespaceId = namespaces.findBySlug(namespace).orElseThrow(PluginRescanService::notFound).getId();
        Plugin plugin = plugins.findLockedByNamespaceIdAndSlug(namespaceId, slug, false).stream()
                .findFirst().orElseThrow(PluginRescanService::notFound);
        if (!actor.canManage(plugin)) {
            throw new DomainForbiddenException("error.forbidden");
        }
        PluginVersion version = versions.findByPluginIdAndVersion(plugin.getId(), number)
                .orElseThrow(PluginRescanService::notFound);
        if (version.getStatus() != PluginVersionStatus.LISTED && version.getStatus() != PluginVersionStatus.YANKED) {
            throw new com.iflytek.dshhub.domain.shared.exception.DomainConflictException("plugin.error.versionNotReviewable");
        }
        long accepted = jdbc.queryForObject("""
                SELECT count(*) FROM plugin_rescan_job
                WHERE version_id = ? AND actor IS NOT NULL AND requested_at > now() - interval '1 hour'
                """, Long.class, version.getId());
        if (accepted >= 5) {
            throw new RescanLimitExceeded();
        }
        jdbc.update("INSERT INTO plugin_rescan_job (version_id, actor) VALUES (?, ?)",
                version.getId(), actor.identity().id());
        audit.record(actor.identity().id(), "PLUGIN_RESCAN_REQUESTED", "PLUGIN_VERSION", version.getId(),
                requestId.current(), request.clientIp(), request.userAgent(),
                json.valueToTree(Map.of("version", number)).toString());
    }

    @Transactional
    public int startUpgrade(String toolVersion, String userId, AuditRequestContext request) {
        int queued = queueUpgrade(toolVersion, Integer.MAX_VALUE);
        audit.record(userId, "PLUGIN_RESCAN_BACKFILL_REQUESTED", "PLUGIN_INDEX", null,
                requestId.current(), request.clientIp(), request.userAgent(),
                json.valueToTree(Map.of("targetToolVersion", toolVersion, "queued", queued)).toString());
        return queued;
    }

    public void queueUpgrade(String toolVersion) {
        queueUpgrade(toolVersion, 50);
    }

    private int queueUpgrade(String toolVersion, int limit) {
        if (toolVersion.isBlank()) {
            return 0;
        }
        return jdbc.update("""
                INSERT INTO plugin_rescan_job (version_id, target_tool_version)
                SELECT v.id, ?
                FROM plugin_version v
                JOIN plugin p ON p.id = v.plugin_id
                JOIN plugin_scan_report r ON r.id = v.scan_report_id
                WHERE v.status = 'LISTED' AND p.status = 'LISTED' AND r.tool_version <> ?
                  AND NOT EXISTS (
                      SELECT 1 FROM plugin_rescan_job j WHERE j.version_id = v.id AND j.target_tool_version = ?
                  )
                ORDER BY v.id LIMIT ?
                ON CONFLICT DO NOTHING
                """, toolVersion, toolVersion, toolVersion, limit);
    }

    public List<Job> claim() {
        String token = UUID.randomUUID().toString();
        return jdbc.query("""
                UPDATE plugin_rescan_job j SET claim_token = ?, lease_until = now() + interval '10 minutes',
                    attempt_count = j.attempt_count + 1
                WHERE j.id = (
                    SELECT q.id FROM plugin_rescan_job q
                    WHERE q.completed_at IS NULL AND (q.lease_until IS NULL OR q.lease_until <= now())
                      AND q.next_attempt_at <= now()
                      AND NOT EXISTS (
                          SELECT 1 FROM plugin_rescan_job prior
                          WHERE prior.version_id = q.version_id AND prior.completed_at IS NULL AND prior.id < q.id
                      )
                    ORDER BY q.id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                RETURNING j.id, version_id, actor, target_tool_version, claim_token, attempt_count
                """, (rs, row) -> new Job(rs.getLong("id"), rs.getLong("version_id"), rs.getString("actor"),
                        rs.getString("target_tool_version"), rs.getString("claim_token"), rs.getInt("attempt_count")), token);
    }

    @Transactional(readOnly = true)
    public Artifact artifact(Job job) {
        PluginVersion version = versions.findById(job.versionId()).orElseThrow(PluginRescanService::notFound);
        PluginSubmission submission = submissions.findByPluginVersionId(version.getId())
                .orElseThrow(PluginRescanService::notFound);
        return new Artifact(version, submission);
    }

    @Transactional
    public void complete(Job job, TrustCheckReport result, PluginScanDecision.ScanJudgement judgement) {
        boolean retry = judgement.isError() && job.targetToolVersion() != null && job.attemptCount() < 4;
        int completed = jdbc.update("""
                UPDATE plugin_rescan_job
                SET completed_at = CASE WHEN ? THEN NULL ELSE now() END,
                    next_attempt_at = now() + INTERVAL '5 minutes' * ?,
                    lease_until = NULL, claim_token = NULL
                WHERE id = ? AND claim_token = ? AND completed_at IS NULL
                """, retry, job.attemptCount(), job.id(), job.claimToken());
        if (completed != 1) {
            return;
        }
        Long pluginId = jdbc.queryForObject("SELECT plugin_id FROM plugin_version WHERE id = ?", Long.class,
                job.versionId());
        Plugin plugin = plugins.findLockedById(pluginId).orElseThrow(PluginRescanService::notFound);
        PluginSubmission submission = submissions.findByPluginVersionId(job.versionId())
                .orElseThrow(PluginRescanService::notFound);
        // Serialize report numbering against all other rescans of this plugin.
        int attempt = jdbc.queryForObject("""
                SELECT coalesce(max(attempt_no), 0) + 1 FROM plugin_scan_report WHERE plugin_submission_id = ?
                """, Integer.class, submission.getId());
        PluginVersion version = versions.findById(job.versionId()).orElseThrow(PluginRescanService::notFound);
        PluginScanVerdict previous = version.getScanVerdict();
        PluginScanReport report = state.buildReport(submission.getId(), attempt, result, judgement,
                version.getSha512(), (int) Math.min(result.durationMs(), Integer.MAX_VALUE));
        report.setPluginVersionId(version.getId());
        report = reports.save(report);
        if (judgement.isError()) {
            if (job.targetToolVersion() != null && !retry) {
                log.warn("Plugin scanner upgrade rescan exhausted: versionId={}, targetToolVersion={}, reportId={}",
                        job.versionId(), job.targetToolVersion(), report.getId());
            }
            return;
        }
        boolean waived = judgement.isRed() && result.fingerprint() != null
                && waivers.findByFingerprint(plugin.getPackageName(), version.getVersion(), result.fingerprint())
                .filter(PluginScanWaiver::isEffective).isPresent();
        version.attachScanReport(report.getId(), judgement.verdict());
        version.clearScanWaiver();
        if (waived) {
            version.markWaivedRed();
        }
        versions.save(version);
        if (version.getId().equals(plugin.getLatestVersionId())) {
            plugin.pointToLatestVersion(version.getId(), judgement.verdict());
        }
        if (judgement.isRed() && !waived && version.getStatus() == PluginVersionStatus.LISTED
                && plugin.getStatus() == PluginStatus.LISTED
                && (job.targetToolVersion() == null || previous == PluginScanVerdict.CLEAR)) {
            String actor = job.actor() == null ? plugin.getCreatedBy() : job.actor();
            plugin.hide(actor, "SCAN_DRIFT");
            var detail = Map.of("affectedVersions", List.of(version.getVersion()),
                    "packageName", plugin.getPackageName(), "previousVerdict",
                    previous == null ? "unknown" : previous.dbValue(), "newVerdict", "red",
                    "codes", result.redLineCodes(), "reportUrl", "/api/v1/plugins/scan-reports/" + report.getId());
            audit.record(actor, "PLUGIN_AUTO_HIDDEN_SCAN_DRIFT", "PLUGIN_VERSION", version.getId(),
                    requestId.current(), null, null, json.valueToTree(detail).toString());
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    driftAlerts.increment();
                    log.warn("P1 plugin scan drift: pluginId={}, differences={}", plugin.getId(), detail);
                }
            });
        }
        plugins.save(plugin);
        index.markDirty();
    }

    private static DomainNotFoundException notFound() {
        return new DomainNotFoundException("error.notFound");
    }
}
