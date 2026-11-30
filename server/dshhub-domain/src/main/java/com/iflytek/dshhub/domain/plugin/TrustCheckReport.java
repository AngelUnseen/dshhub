package com.iflytek.dshhub.domain.plugin;

import java.util.List;
import java.util.Map;

/** 扫描器响应，由 {@link PluginScanDecision} 一类的裁决调用方消费。 */
public record TrustCheckReport(PluginScanVerdict verdict,
                               List<String> capabilities,
                               List<String> redLineCodes,
                               Map<String, Object> summary,
                               String fingerprint,
                               String toolVersion,
                               int schemaVersion,
                               long durationMs) {
}
