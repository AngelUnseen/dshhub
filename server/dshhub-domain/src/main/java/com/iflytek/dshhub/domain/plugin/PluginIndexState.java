package com.iflytek.dshhub.domain.plugin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;

/**
 * 单行脏标记与世代号（DDL §6.2）。
 *
 * <p>多副本安全来自 {@code UPDATE ... WHERE dirty AND lease expired RETURNING}，
 * 不引入分布式锁；认领时 gen 前进，构建完成时若 gen 已超前则再跑一轮。
 */
@Entity
@Table(name = "plugin_index_state")
public class PluginIndexState {

    @Id
    private short id = 1;

    @Column(nullable = false)
    private boolean dirty = true;

    @Column(nullable = false)
    private long gen;

    @Column(name = "built_gen", nullable = false)
    private long builtGen;

    @Column(name = "dirty_marked_at")
    private Instant dirtyMarkedAt;

    @Column(name = "lease_until")
    private Instant leaseUntil;

    @Column(name = "lease_owner", length = 64)
    private String leaseOwner;

    @Column(name = "current_key", length = 512)
    private String currentKey;

    @Column(name = "current_etag", length = 128)
    private String currentEtag;

    @Column(name = "current_size_bytes")
    private Long currentSizeBytes;

    @Column(name = "last_built_at")
    private Instant lastBuiltAt;

    @Column(name = "last_error", length = 2000)
    private String lastError;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected PluginIndexState() {
    }

        /** 与迁移中的 {@code INSERT INTO plugin_index_state (id, dirty) VALUES (1, TRUE)} seed 对齐。 */
    public static PluginIndexState seeded() {
        PluginIndexState state = new PluginIndexState();
        state.id = 1;
        state.dirty = true;
        state.gen = 0L;
        state.builtGen = 0L;
        return state;
    }

    @PrePersist
    void onCreate() {
        this.id = 1;
        this.updatedAt = Instant.now(Clock.systemUTC());
    }

    public short getId() {
        return id;
    }

    public boolean isDirty() {
        return dirty;
    }

    public long getGen() {
        return gen;
    }

    public long getBuiltGen() {
        return builtGen;
    }

    public Instant getLeaseUntil() {
        return leaseUntil;
    }

    public String getLeaseOwner() {
        return leaseOwner;
    }

    public String getCurrentKey() {
        return currentKey;
    }

    public String getLastError() {
        return lastError;
    }

    public Instant getLastBuiltAt() {
        return lastBuiltAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void markDirty(Instant now) {
        this.dirty = true;
        this.dirtyMarkedAt = now == null ? Instant.now(Clock.systemUTC()) : now;
        this.updatedAt = Instant.now(Clock.systemUTC());
    }

    public void claim(long nextGen, Instant leaseUntil, String owner) {
        if (nextGen <= gen) {
            throw new IllegalArgumentException("gen must advance on claim");
        }
        if (owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("owner must not be blank");
        }
        this.gen = nextGen;
        this.leaseUntil = leaseUntil;
        this.leaseOwner = owner;
        this.updatedAt = Instant.now(Clock.systemUTC());
    }

    public void markBuilt(String key, String etag, long size, Instant builtAt, String error) {
        this.builtGen = this.gen;
        this.currentKey = key;
        this.currentEtag = etag;
        this.currentSizeBytes = size;
        this.lastBuiltAt = builtAt == null ? Instant.now(Clock.systemUTC()) : builtAt;
        this.lastError = error;
        this.dirty = false;
        this.leaseUntil = null;
        this.leaseOwner = null;
        this.updatedAt = Instant.now(Clock.systemUTC());
    }
}
