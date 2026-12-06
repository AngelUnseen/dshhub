package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.PluginVersionStatus;

/**
 * 受理结果：同步创建版本后返回版本 ID 和当前状态。
 *
 * @param versionId 已创建的版本 id
 * @param status 受理后的版本状态，恒为 {@code DRAFT}
 * @param pollAfterMs 建议轮询间隔
 */
public record PluginSubmitAccepted(Long versionId, String status, long pollAfterMs) {

    public static final long DEFAULT_POLL_AFTER_MS = 2000L;

    public static PluginSubmitAccepted of(Long versionId) {
        return new PluginSubmitAccepted(versionId,
                PluginVersionStatus.DRAFT.name(), DEFAULT_POLL_AFTER_MS);
    }
}
