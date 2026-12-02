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
 * 以 {@code package@version + fingerprint} 为键的红线放行（DDL §6.2）。
 *
 * <p>同指纹重扫仍然有效；内容变化产生新指纹后自动失效。撤销放行写 revoked_* 审计列，
 * 不删行。
 */
@Entity
@Table(name = "plugin_scan_waiver")
public class PluginScanWaiver {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "package_name", nullable = false, length = 214)
    private String packageName;

    @Column(nullable = false, length = 64)
    private String version;

    @Column(nullable = false, length = 128)
    private String fingerprint;

    @Column(name = "first_submission_id", nullable = false)
    private Long firstSubmissionId;

    // 放行时命中的红线 code 快照，供治理侧与审计回溯；用户侧不展示（PRD v2.20 ②）。
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "red_line_codes", nullable = false, columnDefinition = "jsonb")
    private String redLineCodes = "[]";

    @Column(name = "waived_by", nullable = false, length = 255)
    private String waivedBy;

    @Column(name = "waived_at", nullable = false)
    private Instant waivedAt;

    @Column(name = "waive_reason", nullable = false, length = 1000)
    private String waiveReason;

    @Column(name = "revoked_by", length = 255)
    private String revokedBy;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    protected PluginScanWaiver() {
    }

    public PluginScanWaiver(String packageName, String version, String fingerprint,
                            Long firstSubmissionId, String waivedBy, String waiveReason) {
        this.packageName = Objects.requireNonNull(packageName, "packageName must not be null");
        this.version = Objects.requireNonNull(version, "version must not be null");
        this.fingerprint = Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        this.firstSubmissionId = Objects.requireNonNull(firstSubmissionId, "submissionId must not be null");
        this.waivedBy = Objects.requireNonNull(waivedBy, "waivedBy must not be null");
        if (waiveReason == null || waiveReason.trim().length() < 4) {
            throw new IllegalArgumentException("waiveReason must contain at least 4 characters");
        }
        this.waiveReason = waiveReason;
        this.waivedAt = Instant.now(Clock.systemUTC());
    }

    @PrePersist
    void onCreate() {
        if (this.waivedAt == null) {
            this.waivedAt = Instant.now(Clock.systemUTC());
        }
    }

    public Long getId() {
        return id;
    }

    public String getPackageName() {
        return packageName;
    }

    public String getVersion() {
        return version;
    }

    public String getFingerprint() {
        return fingerprint;
    }

    public String getRedLineCodes() {
        return redLineCodes;
    }

    public void setRedLineCodes(String redLineCodes) {
        this.redLineCodes = Objects.requireNonNull(redLineCodes, "redLineCodes must not be null");
    }

    public String getWaivedBy() {
        return waivedBy;
    }

    public String getWaiveReason() {
        return waiveReason;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public boolean isEffective() {
        return revokedBy == null && revokedAt == null;
    }

    public void revoke(String actor) {
        if (actor == null || actor.isBlank()) {
            throw new IllegalArgumentException("actor must not be blank");
        }
        if (!isEffective()) {
            return;
        }
        this.revokedBy = actor;
        this.revokedAt = Instant.now(Clock.systemUTC());
    }
}
