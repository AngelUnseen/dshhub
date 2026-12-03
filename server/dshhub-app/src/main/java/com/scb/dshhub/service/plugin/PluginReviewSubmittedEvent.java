package com.scb.dshhub.service.plugin;

import java.time.Instant;

public record PluginReviewSubmittedEvent(Long reviewId, Long namespaceId, String packageName,
                                         String version, Instant occurredAt) {}
