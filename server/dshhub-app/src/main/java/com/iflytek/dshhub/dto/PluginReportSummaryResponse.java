package com.iflytek.dshhub.dto;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

public record PluginReportSummaryResponse(Long id, Long pluginId, String packageName, String version,
                                          String reporter, String reasonCode, Instant createdAt) {
    public PluginReportSummaryResponse {
        reporter = UUID.nameUUIDFromBytes(reporter.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
