package com.scb.dshhub.domain.plugin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * 按版本的复制提示词计数，与技能侧 {@code SkillVersionStats} 逐列同构。
 *
 * <p>一行一版本，主键就是版本 id：不存在"事件流"与"日汇总"的分层，也没有去重键与日期维度。
 * 口径与技能侧一致——发生即 +1，重复点击重复计数；跨版本合计落在
 * {@link Plugin#getPromptCopyCount()}，本表只补版本维度。
 *
 * <p>写入走 {@link PluginVersionStatsRepository} 的原地 UPSERT（并发安全由唯一键保证），
 * 本实体不承担自增逻辑：计数是数据库侧原子操作，不经过"读-改-写"。
 */
@Entity
@Table(name = "plugin_version_stats")
public class PluginVersionStats {

    @Id
    @Column(name = "plugin_version_id", nullable = false)
    private Long pluginVersionId;

    /** 冗余的插件 id：按插件删/查时不必回 join 版本表，与 skill_version_stats.skill_id 同义。 */
    @Column(name = "plugin_id", nullable = false)
    private Long pluginId;

    @Column(name = "prompt_copy_count", nullable = false)
    private long promptCopyCount;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected PluginVersionStats() {
    }

    public PluginVersionStats(Long pluginVersionId, Long pluginId) {
        this.pluginVersionId = Objects.requireNonNull(pluginVersionId, "pluginVersionId must not be null");
        this.pluginId = Objects.requireNonNull(pluginId, "pluginId must not be null");
    }

    @PrePersist
    protected void onCreate() {
        updatedAt = Instant.now(Clock.systemUTC());
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now(Clock.systemUTC());
    }

    public Long getPluginVersionId() {
        return pluginVersionId;
    }

    public Long getPluginId() {
        return pluginId;
    }

    public long getPromptCopyCount() {
        return promptCopyCount;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
