package com.iflytek.dshhub.domain.plugin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * 插件与技能共用标签词表的多对多关联（PRD §8.3 v2.21）。
 *
 * <p>唯一键是 {@code uq_plugin_label(plugin_id, label_id)}；不新建插件专用词表，
 * 也不硬编码 slug。
 */
@Entity
@Table(name = "plugin_label", uniqueConstraints = @UniqueConstraint(
        name = "uq_plugin_label", columnNames = {"plugin_id", "label_id"}))
public class PluginLabel {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "plugin_id", nullable = false)
    private Long pluginId;

    @Column(name = "label_id", nullable = false)
    private Long labelId;

    @Column(name = "created_by", length = 128)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PluginLabel() {
    }

    public PluginLabel(Long pluginId, Long labelId, String createdBy) {
        this.pluginId = Objects.requireNonNull(pluginId, "pluginId must not be null");
        this.labelId = Objects.requireNonNull(labelId, "labelId must not be null");
        this.createdBy = createdBy;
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

    public Long getLabelId() {
        return labelId;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
