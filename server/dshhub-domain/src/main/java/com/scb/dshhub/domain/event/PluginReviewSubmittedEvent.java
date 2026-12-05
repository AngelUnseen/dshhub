package com.scb.dshhub.domain.event;

import java.time.Instant;

/**
 * 插件版本提交审核事件：审核任务落库后由领域层发出，通知与待办在应用层消费。
 */
public record PluginReviewSubmittedEvent(Long reviewId, Long namespaceId, String packageName,
                                         String version, Instant occurredAt) {}
