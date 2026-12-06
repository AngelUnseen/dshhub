package com.scb.dshhub.dto;

/**
 * {@code POST /api/v1/plugins/submissions} 的 202 响应体（design §4.1）。
 *
 * <p>受理成功后返回已创建的版本 ID、版本状态和建议轮询间隔。
 */
public record PluginSubmissionAcceptedResponse(Long versionId, String status, long pollAfterMs) {
}
