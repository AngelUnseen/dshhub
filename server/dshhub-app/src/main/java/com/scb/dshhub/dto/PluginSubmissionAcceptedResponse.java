package com.scb.dshhub.dto;

/**
 * {@code POST /api/v1/plugins/{ns}/publish} 的 202 响应体（决策定稿 §二 / §六）。
 *
 * <p>受理成功后返回版本 ID、版本状态和建议轮询间隔。幂等重放时 {@code status} 是版本行的
 * 当前状态（不是 {@code DRAFT}），并可能带 {@code guidance}：{@code RETRY} 表示该版本上架失败、
 * 可人工重试。前端据 {@code guidance} 渲染「重试」按钮，不靠状态码反推。
 */
public record PluginSubmissionAcceptedResponse(Long versionId, String status, long pollAfterMs,
                                               String guidance) {
}
