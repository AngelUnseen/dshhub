package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.PluginVersionStatus;

/**
 * 受理结果：同步创建版本后返回版本 ID 和当前状态。
 *
 * @param versionId 已创建（或幂等命中）的版本 id
 * @param status 受理后的版本状态；非构建路径恒为 {@code DRAFT}，构建路径为 {@code BUILDING}
 * @param pollAfterMs 建议轮询间隔
 * @param guidance 仅幂等重放时出现：{@code RETRY} 表示该版本上架失败、可人工重试
 */
public record PluginSubmitAccepted(Long versionId, String status, long pollAfterMs, String guidance) {

    public static final long DEFAULT_POLL_AFTER_MS = 2000L;

    /**
     * 构建路径的轮询间隔。
     *
     * <p>冷装依赖 1–3 分钟，2s 一次轮询只会在两分钟内打 60 次空查询；5s 与扫描中的既有节奏一致，
     * 又不会让「构建完成」延迟可见。
     */
    public static final long BUILD_POLL_AFTER_MS = 5000L;

    public static final String GUIDANCE_RETRY = "RETRY";

    public static PluginSubmitAccepted of(Long versionId) {
        return new PluginSubmitAccepted(versionId,
                PluginVersionStatus.DRAFT.name(), DEFAULT_POLL_AFTER_MS, null);
    }

    /** 受理后进入服务端构建：状态是真实的 {@code BUILDING}，不是 {@code DRAFT}。 */
    public static PluginSubmitAccepted building(Long versionId) {
        return new PluginSubmitAccepted(versionId,
                PluginVersionStatus.BUILDING.name(), BUILD_POLL_AFTER_MS, null);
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
