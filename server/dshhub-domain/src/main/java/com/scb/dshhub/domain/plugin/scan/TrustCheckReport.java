package com.scb.dshhub.domain.plugin.scan;

import java.util.List;
import java.util.Map;

/**
 * 扫描器响应，由 {@link PluginScanDecision} 一类的裁决调用方消费。
 *
 * <p>{@code errors} 是 design §9.4 的 {@code report.errors}：非空即 {@code ERROR}（fail closed）。
 * 它是 T03 在 T02 冻结投影上追加的一项——没有它无法表达"扫描未完成"，而
 * {@code ck_plugin_scan_report_verdict} 只允许 {@code clear/review/red}，{@code ERROR} 不是可落库裁决。
 *
 * @param mandatoryFieldsPresent {@code plugins[0]} 五个硬依赖字段（{@code name/version/spec/capabilities/redLines}）
 *                               是否齐全；缺失按 design §9.4 判 {@code ERROR}，绝不按 {@code clear} 处理
 */
public record TrustCheckReport(PluginScanVerdict verdict,
                               List<String> capabilities,
                               List<String> redLineCodes,
                               Map<String, Object> summary,
                               String fingerprint,
                               String toolVersion,
                               int schemaVersion,
                               long durationMs,
                               List<String> errors,
                               boolean mandatoryFieldsPresent,
                               String evidenceJson) {

    public TrustCheckReport(PluginScanVerdict verdict, List<String> capabilities, List<String> redLineCodes,
                            Map<String, Object> summary, String fingerprint, String toolVersion,
                            int schemaVersion, long durationMs, List<String> errors, boolean mandatoryFieldsPresent) {
        this(verdict, capabilities, redLineCodes, summary, fingerprint, toolVersion, schemaVersion,
                durationMs, errors, mandatoryFieldsPresent, null);
    }

    public TrustCheckReport {
        capabilities = capabilities == null ? null : List.copyOf(capabilities);
        redLineCodes = redLineCodes == null ? null : List.copyOf(redLineCodes);
        summary = summary == null ? Map.of() : Map.copyOf(summary);
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

        /** 结构与硬依赖字段都齐全时的便捷构造（解析器正常路径）。 */
    public static TrustCheckReport ok(PluginScanVerdict verdict,
                                      List<String> capabilities,
                                      List<String> redLineCodes,
                                      Map<String, Object> summary,
                                      String fingerprint,
                                      String toolVersion,
                                      int schemaVersion,
                                      long durationMs) {
        return new TrustCheckReport(verdict, capabilities, redLineCodes, summary, fingerprint,
                toolVersion, schemaVersion, durationMs, List.of(), true);
    }

        /** 报告结构不完整时使用：显式标记硬依赖缺失，供裁决函数判 {@code ERROR}。 */
    public static TrustCheckReport incomplete(int schemaVersion,
                                             String toolVersion,
                                             List<String> errors) {
        return new TrustCheckReport(null, null, null, Map.of(), null, toolVersion, schemaVersion, 0L,
                errors, false);
    }

        /** 是否为"当前可落库的裁决"（{@code ERROR} 不存在对应取值）。 */
    public boolean hasStorableVerdict() {
        return verdict != null;
    }
}
