package com.iflytek.dshhub.dto;

/**
 * {@code POST /api/v1/plugins/submissions} 的 202 响应体（design §4.1）。
 *
 * <p>只有这三个字段：受理成功后前端跳进度页并按 {@code pollAfterMs} 轮询，
 * 进度、阶段、失败原因一律从 {@code GET /submissions/{id}} 取，不在受理响应里预支。
 */
public record PluginSubmissionAcceptedResponse(Long submissionId, String status, long pollAfterMs) {
}
