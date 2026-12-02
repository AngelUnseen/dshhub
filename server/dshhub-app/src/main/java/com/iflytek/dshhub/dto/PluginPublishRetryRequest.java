package com.iflytek.dshhub.dto;

/**
 * 手动重试发布的请求体（design §7.2 / tasks.md T13）：
 * {@code POST /api/v1/plugins/{ns}/{slug}/versions/{version}/publish}。
 *
 * <p>唯一受理的动作是 {@code RETRY}；其他取值（含缺省）一律 400，
 * 避免未来加动作时旧客户端误触发新语义。
 */
public record PluginPublishRetryRequest(String action) {
}
