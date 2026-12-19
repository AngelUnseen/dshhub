package com.scb.dshhub.domain.plugin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;

/**
 * 插件硬删除后对象存储清理失败的重试记录。
 *
 * <p>与 {@code SkillStorageDeletionCompensation} 同构：记录在业务事务提交之后写入，
 * 因此 {@code pluginId} 指向的行可能已不存在，不作为外键使用。</p>
 */
@Entity
@Table(name = "plugin_storage_delete_compensation")
public class PluginStorageDeletionCompensation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "plugin_id")
    private Long pluginId;

    @Column(nullable = false, length = 128)
    private String namespace;

    @Column(nullable = false, length = 128)
    private String slug;

    @Column(name = "storage_keys_json", nullable = false, columnDefinition = "TEXT")
    private String storageKeysJson;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PluginStorageDeletionCompensationStatus status = PluginStorageDeletionCompensationStatus.PENDING;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected PluginStorageDeletionCompensation() {
    }

    public PluginStorageDeletionCompensation(Long pluginId,
                                            String namespace,
                                            String slug,
                                            String storageKeysJson,
                                            String lastError) {
        this.pluginId = pluginId;
        this.namespace = namespace;
        this.slug = slug;
        this.storageKeysJson = storageKeysJson;
        this.lastError = lastError;
    }

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now(Clock.systemUTC());
        createdAt = now;
        updatedAt = now;
    }

    public Long getId() {
        return id;
    }

    public Long getPluginId() {
        return pluginId;
    }

    public String getNamespace() {
        return namespace;
    }

    public String getSlug() {
        return slug;
    }

    public String getStorageKeysJson() {
        return storageKeysJson;
    }

    public PluginStorageDeletionCompensationStatus getStatus() {
        return status;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public String getLastError() {
        return lastError;
    }

    public Instant getLastAttemptAt() {
        return lastAttemptAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void markAttempt(String error) {
        attemptCount += 1;
        lastAttemptAt = Instant.now(Clock.systemUTC());
        lastError = error;
        updatedAt = lastAttemptAt;
    }

    public void markCompleted() {
        status = PluginStorageDeletionCompensationStatus.COMPLETED;
        updatedAt = Instant.now(Clock.systemUTC());
    }
}
