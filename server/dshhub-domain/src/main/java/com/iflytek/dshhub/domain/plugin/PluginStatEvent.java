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

/** 去重后的 view / copy_prompt 事件；绝不作为下载量对外展示。 */
@Entity
@Table(name = "plugin_stat_event")
public class PluginStatEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "plugin_id", nullable = false)
    private Long pluginId;

    @Column(name = "plugin_version_id")
    private Long pluginVersionId;

    @Column(nullable = false, length = 16)
    private String event;

    @Column(name = "dedup_key", nullable = false, length = 128)
    private String dedupKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PluginStatEvent() {
    }

    public PluginStatEvent(Long pluginId, Long pluginVersionId, PluginStatEventType event, String dedupKey) {
        this.pluginId = Objects.requireNonNull(pluginId, "pluginId must not be null");
        this.pluginVersionId = pluginVersionId;
        this.event = Objects.requireNonNull(event, "event must not be null").dbValue();
        this.dedupKey = Objects.requireNonNull(dedupKey, "dedupKey must not be null");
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

    public PluginStatEventType getEvent() {
        return PluginStatEventType.fromDbValue(event);
    }

    public String getDedupKey() {
        return dedupKey;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
