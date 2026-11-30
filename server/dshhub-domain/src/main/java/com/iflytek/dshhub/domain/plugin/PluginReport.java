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

/**
 * 窄表结构的插件举报：只记录并提供只读可见，不做处置状态机（DDL §6.2 第 8 段）。
 * 表里没有 status/handled_* 列，避免出现“半套处置流程”。
 */
@Entity
@Table(name = "plugin_report")
public class PluginReport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "plugin_id", nullable = false)
    private Long pluginId;

    @Column(name = "plugin_version", length = 64)
    private String pluginVersion;

    @Column(name = "reporter_id", nullable = false, length = 255)
    private String reporterId;

    @Column(name = "reason_code", nullable = false, length = 32)
    private String reasonCode;

    @Column(length = 2000)
    private String details;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PluginReport() {
    }

    public PluginReport(Long pluginId, String reporterId, PluginReportReason reasonCode,
                        String details, String pluginVersion) {
        this.pluginId = Objects.requireNonNull(pluginId, "pluginId must not be null");
        this.reporterId = Objects.requireNonNull(reporterId, "reporterId must not be null");
        this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode must not be null").dbValue();
        this.details = details;
        this.pluginVersion = pluginVersion;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now(Clock.systemUTC());
    }

    public Long getId() {
        return id;
    }

    public Long getPluginId() {
        return pluginId;
    }

    public String getPluginVersion() {
        return pluginVersion;
    }

    public String getReporterId() {
        return reporterId;
    }

    public PluginReportReason getReasonCode() {
        return PluginReportReason.fromDbValue(reasonCode);
    }

    public String getDetails() {
        return details;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
