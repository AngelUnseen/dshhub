package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.plugin.PluginSubmissionStatus;

/**
 * 受理结果：{@code 202} + 这三个字段，不含任何进度信息
 * （进度只能从 {@code GET /submissions/{id}} 取，design §4.1）。
 *
 * @param submissionId 受理记录 id
 * @param status 受理后的状态，恒为 {@code RECEIVED}
 * @param pollAfterMs 建议轮询间隔
 */
public record PluginSubmissionAccepted(Long submissionId, String status, long pollAfterMs) {

    public static final long DEFAULT_POLL_AFTER_MS = 2000L;

    public static PluginSubmissionAccepted of(Long submissionId) {
        return new PluginSubmissionAccepted(submissionId,
                PluginSubmissionStatus.RECEIVED.name(), DEFAULT_POLL_AFTER_MS);
    }
}
