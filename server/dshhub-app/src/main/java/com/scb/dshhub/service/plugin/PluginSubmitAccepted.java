package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.PluginVersionStatus;

/**
 * 受理结果：同步创建版本后返回版本 ID 和<b>版本行在这一刻的真实状态</b>。
 *
 * @param versionId 已创建（或幂等命中）的版本 id
 * @param status 受理结束时的真实状态：直发是 {@code PUBLISHING}（需平台代发）或 {@code PUBLISHED}
 *               （免代发），其余路径由扫描接手为 {@code SCANNING}，私有版本扫描后回 {@code UPLOADED}
 * @param pollAfterMs 建议轮询间隔
 * @param guidance 仅幂等重放时出现：{@code RETRY} 表示该版本上架失败、可人工重试
 */
public record PluginSubmitAccepted(Long versionId, String status, long pollAfterMs, String guidance) {

    public static final long DEFAULT_POLL_AFTER_MS = 2000L;

    public static final String GUIDANCE_RETRY = "RETRY";

    /**
     * 受理出口：状态取版本行的真实值，<b>不再有「恒为 DRAFT」的常量分支</b>。
     *
     * <p>写死 {@code DRAFT} 会让直发成功也回一句「本次版本为草稿」，而那一刻库里已经是
     * {@code PUBLISHING} / {@code PUBLISHED}——回执照抄常量等于让前端照着假状态排版。
     */
    public static PluginSubmitAccepted of(Long versionId, PluginVersionStatus status) {
        return new PluginSubmitAccepted(versionId, status.name(), DEFAULT_POLL_AFTER_MS, null);
    }

    /**
     * 幂等重放：状态取版本行当前值，<b>不</b>改写成 DRAFT。
     *
     * <p>写 DRAFT 会让前端以为「刚开始扫描」，而实际可能已经在人工审核里排了两天。
     * 唯一例外是 {@code PUBLISH_FAILED}：那是一个需要人动手的状态，附 {@code RETRY} 指引。
     */
    public static PluginSubmitAccepted replay(Long versionId, PluginVersionStatus status) {
        return new PluginSubmitAccepted(versionId, status.name(), DEFAULT_POLL_AFTER_MS,
                status == PluginVersionStatus.PUBLISH_FAILED ? GUIDANCE_RETRY : null);
    }
}
