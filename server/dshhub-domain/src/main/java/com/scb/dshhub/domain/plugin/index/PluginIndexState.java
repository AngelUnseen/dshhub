package com.scb.dshhub.domain.plugin.index;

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

    /**
     * 认领后的收尾：指针已切换成功（design §4.3 时序图 {@code completeBuilt}）。
     *
     * <p>签名按设计裁决 D2 固定：{@code builtGen} 取<b>认领时</b>的代号而不是当前 {@code gen}
     * ——两者在"构建期间又被标脏"时会不同，用 {@code gen} 会把未发布的那一代误记为已构建。
     *
     * <p>{@code dirty} 的重算规则同样是 D2 的一部分：只有认领之后发生的标脏才算"新一轮待建"，
     * 认领之前的标脏已经被这一代索引覆盖掉了。这样 worker 才能在
     * {@code dirty == true} 时于同一轮立即再跑一次，而不必等下一个 tick。
     *
     * @param claimedGen 认领时前进到的世代号
     * @param claimedAt 认领时刻（用于判断标脏是否发生在其后）
     * @param key 已发布的版本化索引对象键
     * @param etag 指针的强 ETag
     * @param size 索引字节数
     * @param builtAt 构建完成时刻
     * @param error {@code last_error}；成功时为 {@code null}
     */
    public void markBuilt(long claimedGen,
                          Instant claimedAt,
                          String key,
                          String etag,
                          long size,
                          Instant builtAt,
                          String error) {
        this.builtGen = claimedGen;
        this.currentKey = key;
        this.currentEtag = etag;
        this.currentSizeBytes = size;
        this.lastBuiltAt = builtAt == null ? Instant.now(Clock.systemUTC()) : builtAt;
        this.lastError = error;
        this.dirty = dirtyMarkedAt != null && claimedAt != null && dirtyMarkedAt.isAfter(claimedAt);
        this.leaseUntil = null;
        this.leaseOwner = null;
        this.updatedAt = Instant.now(Clock.systemUTC());
    }

    /**
     * 构建失败时的收尾（design §4.3 时序图 {@code releaseWithError}）。
     *
     * <p>与 {@link #markBuilt} 的区别只有两点，但两点都是硬约束：
     * <ol>
     *   <li><b>指针与 {@code current_key} / {@code built_gen} 一律不动</b>——失败时保留上一版索引继续服务
     *       （{@code PRD §8.6}），把 {@code current_key} 写成 {@code null} 会让 {@code /dsh/index.json} 直接 404；</li>
     *   <li><b>{@code dirty} 保持 {@code true}</b>，否则这一代失败后再也不会被重建（没有任何东西会再标脏）。</li>
     * </ol>
     *
     * @param claimedAt 认领时刻（保留用于诊断与后续 tick 的租约判定）
     * @param error {@code last_error} 文本，格式 {@code V{n}: 中文短语}
     */
    public void releaseWithError(Instant claimedAt, String error) {
        this.lastError = error;
        this.dirty = true;
        this.leaseUntil = null;
        this.leaseOwner = null;
        this.updatedAt = Instant.now(Clock.systemUTC());
    }

    /** 可用性诊断：是否仍有未生效的标脏（{@code /api/v1/plugins/market} 的 {@code indexState.dirty}）。 */
    public long getBuiltGenForRead() {
        return builtGen;
    }

    public String getCurrentEtag() {
        return currentEtag;
    }

    public Long getCurrentSizeBytes() {
        return currentSizeBytes;
    }
}
