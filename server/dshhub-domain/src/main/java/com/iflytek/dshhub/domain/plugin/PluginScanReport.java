package com.iflytek.dshhub.domain.plugin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 每次扫描尝试一行，归属以提交为准而非版本。
 *
 * <p>红线结果是 {@code SUCCESS + RED} 且没有版本，所以报告始终有挂载点；
 * 重扫新增一行，旧行永不覆盖。
 */
@Entity
@Table(name = "plugin_scan_report")
public class PluginScanReport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "plugin_submission_id", nullable = false)
    private Long pluginSubmissionId;

    @Column(name = "plugin_version_id")
    private Long pluginVersionId;

    @Column(name = "attempt_no", nullable = false)
    private int attemptNo;

    @Column(nullable = false, length = 16)
    private String status;

    @Column(length = 16)
    private String verdict;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private String capabilities = "[]";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "red_line_codes", nullable = false, columnDefinition = "jsonb")
    private String redLineCodes = "[]";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private String summary = "{}";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String report;

    @Column(name = "report_truncated", nullable = false)
    private boolean reportTruncated;

    @Column(name = "tool_version", nullable = false, length = 64)
    private String toolVersion;

    @Column(name = "schema_version", nullable = false)
    private int schemaVersion;

    @Column(length = 128)
    private String fingerprint;

    @Column(name = "tarball_sha512", length = 128)
    private String tarballSha512;

    @Column(name = "duration_ms")
    private Integer durationMs;

    @Column(name = "error_message", length = 2000)
    private String errorMessage;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PluginScanReport() {
    }

    public PluginScanReport(Long pluginSubmissionId, int attemptNo, ScanReportStatus status,
                            PluginScanVerdict verdict, String toolVersion, int schemaVersion) {
        this.pluginSubmissionId = Objects.requireNonNull(pluginSubmissionId, "submissionId must not be null");
        if (attemptNo < 1) {
            throw new IllegalArgumentException("attemptNo must start at 1");
        }
        this.attemptNo = attemptNo;
        this.status = Objects.requireNonNull(status, "status must not be null").name();
        this.verdict = verdict == null ? null : verdict.dbValue();
        this.toolVersion = Objects.requireNonNull(toolVersion, "toolVersion must not be null");
        if (schemaVersion <= 0) {
            throw new IllegalArgumentException("schemaVersion must be positive");
        }
        this.schemaVersion = schemaVersion;
        if (status == ScanReportStatus.FAILED && verdict != null) {
            throw new IllegalArgumentException("a failed attempt must not carry a verdict");
        }
        if (status == ScanReportStatus.SUCCESS && verdict == null) {
            throw new IllegalArgumentException("a successful attempt must carry a verdict");
        }
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now(Clock.systemUTC());
    }

    public Long getId() {
        return id;
    }

    public Long getPluginSubmissionId() {
        return pluginSubmissionId;
    }

    public Long getPluginVersionId() {
        return pluginVersionId;
    }

    public int getAttemptNo() {
        return attemptNo;
    }

    public ScanReportStatus getStatus() {
        return ScanReportStatus.valueOf(status);
    }

    public PluginScanVerdict getVerdict() {
        return verdict == null ? null : PluginScanVerdict.fromDbValue(verdict);
    }

    public String getFingerprint() {
        return fingerprint;
    }

    public String getTarballSha512() {
        return tarballSha512;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setPluginVersionId(Long pluginVersionId) {
        this.pluginVersionId = pluginVersionId;
    }

    public void setFingerprint(String fingerprint) {
        this.fingerprint = fingerprint;
    }

    public void setTarballSha512(String tarballSha512) {
        this.tarballSha512 = tarballSha512;
    }

    public void setReport(String report, boolean truncated) {
        this.report = report;
        this.reportTruncated = truncated;
    }

    public void setRedLineCodes(String json) {
        this.redLineCodes = Objects.requireNonNull(json, "redLineCodes must not be null");
    }

    public void setSummary(String json) {
        this.summary = Objects.requireNonNull(json, "summary must not be null");
    }

    public void setCapabilities(String json) {
        this.capabilities = Objects.requireNonNull(json, "capabilities must not be null");
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public void setDurationMs(Integer durationMs) {
        this.durationMs = durationMs;
    }
}
