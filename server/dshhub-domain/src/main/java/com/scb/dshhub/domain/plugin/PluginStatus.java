package com.scb.dshhub.domain.plugin;

/**
 * 插件容器的治理状态，与 {@code plugin.status} 中的取值逐字一致。
 *
 * <p>与技能侧 {@code SkillStatus} 同构：只表达「容器是否归档」，不表达发布进度。
 * <ul>
 *   <li>{@link #ACTIVE}：容器可用。是否已发布由 {@link Plugin#isPublished()} 派生
 *       （存在已发布版本且未被隐藏），待审/待代发同理。</li>
 *   <li>{@link #ARCHIVED}：归档。禁止新版本、禁止分发，元数据保留，包名继续占用。</li>
 * </ul>
 *
 * <p>刻意不存在 {@code PENDING} / {@code PUBLISHED} / {@code HIDDEN} / {@code BLOCKED} /
 * {@code REMOVED}：这几个值曾经把四种不同维度塞进同一个枚举——发布进度（可由版本与最新指针派生）、
 * 隐藏（独立布尔）、黑名单（已废弃，封禁对象是包名而不是插件行）、软删（由归档取代）。
 */
public enum PluginStatus {
    ACTIVE,
    ARCHIVED
}
