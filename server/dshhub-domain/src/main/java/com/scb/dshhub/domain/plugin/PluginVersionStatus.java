package com.scb.dshhub.domain.plugin;

/**
 * 七个版本状态，由 design §5.2 固定。
 *
 * <p>命名与技能侧 {@code SkillVersionStatus} 对齐：等待审核是 {@code PENDING_REVIEW}（不是
 * {@code REVIEW_PENDING}），已发布是 {@code PUBLISHED}（不是 {@code LISTED}）——同一个语义曾经有两个
 * 词序相反的写法，同时出现在一个 service 里时 grep 无法区分，已统一。
 *
 * <p>刻意<strong>不</strong>与技能侧对齐的四个值，都有链路原因，不要为了“看起来一致”补上：
 * <ul>
 *   <li>{@code DRAFT} / {@code UPLOADED}：插件版本行在扫描通过时才创建
 *       （{@code PluginSubmitStateService#markScanPassed}），扫描之前没有这一行。</li>
 *   <li>{@code SCANNING} / {@code SCAN_FAILED}：扫描进度记在提交单上
 *       （{@link PluginSubmitStatus}），不记在版本上；扫描失败时版本行同样还不存在。</li>
 * </ul>
 * 技能侧也没有 {@code SCAN_PASSED} / {@code APPROVED} / {@code PUBLISHING}：它的扫描是异步任务、
 * 发布不需要“代发到内部源”这一步。强行补齐会造出永远不可达的死状态。
 */
public enum PluginVersionStatus {
    SCAN_PASSED,
    PENDING_REVIEW,
    APPROVED,
    PUBLISHING,
    PUBLISHED,
    REJECTED,
    YANKED
}
