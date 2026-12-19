package com.scb.dshhub.domain.plugin;

import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/** Durable internal publication work, keyed by the plugin version. */
@Entity
@Table(name = "plugin_publication_task")
public class PluginPublicationTask {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "plugin_version_id", nullable = false)
    private Long pluginVersionId;

    @Column(nullable = false, length = 16)
    private String status = "READY";

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "lease_owner", length = 64)
    private String leaseOwner;

    @Column(name = "lease_until")
    private Instant leaseUntil;

    @Column(name = "last_error_code", length = 64)
    private String lastErrorCode;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected PluginPublicationTask() { }

    public PluginPublicationTask(Long pluginVersionId, Instant now) {
        this.pluginVersionId = Objects.requireNonNull(pluginVersionId);
        this.nextAttemptAt = Objects.requireNonNull(now);
        this.createdAt = now;
        this.updatedAt = now;
    }

    public Long getId() { return id; }
    public Long getPluginVersionId() { return pluginVersionId; }
    public String getStatus() { return status; }
    public int getAttemptCount() { return attemptCount; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public String getLeaseOwner() { return leaseOwner; }
    public Instant getLeaseUntil() { return leaseUntil; }
    public String getLastErrorCode() { return lastErrorCode; }

    public void claim(String owner, Instant now, Duration lease) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(now);
        Objects.requireNonNull(lease);
        if (owner.isBlank() || owner.length() > 64 || lease.isZero() || lease.isNegative()
                || !("READY".equals(status) && !nextAttemptAt.isAfter(now)
                || "CLAIMED".equals(status) && leaseUntil != null && !leaseUntil.isAfter(now))) {
            throw new DomainConflictException("PLUGIN_PUBLICATION_TASK_NOT_CLAIMABLE", pluginVersionId);
        }
        status = "CLAIMED";
        attemptCount++;
        leaseOwner = owner;
        leaseUntil = now.plus(lease);
        updatedAt = now;
    }

    public void retry(String owner, Instant now, Instant nextAttempt, String errorCode) {
        requireOwner(owner, now);
        status = "READY";
        nextAttemptAt = Objects.requireNonNull(nextAttempt);
        lastErrorCode = Objects.requireNonNull(errorCode);
        clearLease();
        updatedAt = Objects.requireNonNull(now);
    }

    public void complete(String owner, Instant now) {
        requireOwner(owner, now);
        status = "DONE";
        lastErrorCode = null;
        clearLease();
        updatedAt = Objects.requireNonNull(now);
    }

    public void fail(String owner, Instant now, String errorCode) {
        requireOwner(owner, now);
        status = "FAILED";
        lastErrorCode = Objects.requireNonNull(errorCode);
        clearLease();
        updatedAt = Objects.requireNonNull(now);
    }

    public void restart(Instant now) {
        Objects.requireNonNull(now);
        if (!"FAILED".equals(status)) {
            throw new DomainConflictException("PLUGIN_PUBLICATION_TASK_NOT_RESTARTABLE", pluginVersionId);
        }
        status = "READY";
        attemptCount = 0;
        nextAttemptAt = now;
        lastErrorCode = null;
        updatedAt = now;
    }

    private void requireOwner(String owner, Instant now) {
        if (!"CLAIMED".equals(status) || !Objects.equals(leaseOwner, owner)
                || leaseUntil == null || !leaseUntil.isAfter(Objects.requireNonNull(now))) {
            throw new DomainConflictException("PLUGIN_PUBLICATION_TASK_LEASE_LOST", pluginVersionId);
        }
    }

    private void clearLease() {
        leaseOwner = null;
        leaseUntil = null;
    }
}
