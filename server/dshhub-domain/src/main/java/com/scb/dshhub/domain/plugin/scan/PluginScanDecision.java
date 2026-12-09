package com.scb.dshhub.domain.plugin.scan;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 四裁决 fail-closed 判定（design §9.4）。
 *
 * <p>判定只看 {@code redLines} + {@code capabilities}（以及"报告是否可用"），
 * <b>刻意不看</b> {@code score} / {@code band}：分数是工具内部权重，跨版本不可比，
 * 用它做闸门会让"工具升级"变成"上架结论变化"。
 *
 * <p>{@code ERROR} 不是可落库裁决（{@code ck_plugin_scan_report_verdict} 只收
 * {@code clear/review/red}），因此 {@link ScanJudgement#verdict()} 在 {@code ERROR} 时为 {@code null}；
 * 调用方必须先看 {@link ScanJudgement#outcome()}。
 */
@Component
public class PluginScanDecision {

    /** 可读 {@code schemaVersion} 集合；变更必须与解析器同一个 PR（design §9.5）。 */
    public static final Set<Integer> SUPPORTED_SCHEMA_VERSIONS = Set.of(2);

    /** 解析失败/结构不可用时的稳定错误码（design §7.4.1 异步 3 条之一）。 */
    public static final String INVALID_REPORT_CODE = "PLUGIN_SCAN_INVALID_REPORT";

    /** fail-closed 的"扫描未完成"稳定错误码（重试耗尽后落此码）。 */
    public static final String SCAN_FAILED_CODE = "PLUGIN_SCAN_FAILED";

    /** 命中红线的稳定错误码。 */
    public static final String RED_LINE_CODE = "PLUGIN_SCAN_RED_LINE";

    public enum ScanOutcome {
        RED,
        REVIEW,
        CLEAR,
        ERROR
    }

    /**
     * 一次裁决结果。{@code verdict} 为 {@code ERROR} 时为 {@code null}；{@code errorCode} 只在
     * {@code ERROR} 时有值，用于终态落库与审计，不含证据片段。
     */
    public record ScanJudgement(ScanOutcome outcome, PluginScanVerdict verdict,
                                String errorCode, String errorDetail) {

        public ScanJudgement {
            if (outcome == null) {
                throw new IllegalArgumentException("outcome must not be null");
            }
            if ((outcome == ScanOutcome.ERROR) != (verdict == null)) {
                throw new IllegalArgumentException("only ERROR may carry a null verdict");
            }
        }

        public boolean isError() {
            return outcome == ScanOutcome.ERROR;
        }

        public boolean isRed() {
            return outcome == ScanOutcome.RED;
        }

        public boolean blocksIndex() {
            return outcome == ScanOutcome.RED;
        }

        public boolean allowsPublication() {
            return outcome == ScanOutcome.REVIEW || outcome == ScanOutcome.CLEAR;
        }
    }

    /**
     * 四裁决判定。任一步失败即 {@code ERROR}，不走后续步骤（design §9.5 的固定顺序）。
     */
    public ScanJudgement judge(TrustCheckReport report) {
        if (report == null) {
            return new ScanJudgement(ScanOutcome.ERROR, null, SCAN_FAILED_CODE, "scan report missing");
        }
        if (!SUPPORTED_SCHEMA_VERSIONS.contains(report.schemaVersion())) {
            return new ScanJudgement(ScanOutcome.ERROR, null, INVALID_REPORT_CODE,
                    "unsupported scan report schema version");
        }
        if (!report.errors().isEmpty()) {
            return new ScanJudgement(ScanOutcome.ERROR, null, SCAN_FAILED_CODE,
                    "scanner reported errors");
        }
        if (!report.mandatoryFieldsPresent()
                || report.capabilities() == null
                || report.redLineCodes() == null) {
            return new ScanJudgement(ScanOutcome.ERROR, null, INVALID_REPORT_CODE,
                    "scan report is missing mandatory fields");
        }
        if (!report.redLineCodes().isEmpty()) {
            return new ScanJudgement(ScanOutcome.RED, PluginScanVerdict.RED, null, null);
        }
        if (!report.capabilities().isEmpty() || hasPatchOverride(report.summary())) {
            return new ScanJudgement(ScanOutcome.REVIEW, PluginScanVerdict.REVIEW, null, null);
        }
        return new ScanJudgement(ScanOutcome.CLEAR, PluginScanVerdict.CLEAR, null, null);
    }

    /**
     * 与 design 类图同签名的三值入口：{@code ERROR} 不可投影为可落库裁决，
     * 因此这里直接拒绝，避免调用方拿到一个"看起来像 clear"的默认值。
     */
    public PluginScanVerdict verdict(TrustCheckReport report) {
        ScanJudgement judgement = judge(report);
        if (judgement.verdict() == null) {
            throw new IllegalStateException(
                    "an ERROR judgement has no storable verdict: " + judgement.errorDetail());
        }
        return judgement.verdict();
    }

    /**
     * 版本是否可进索引：{@code PUBLISHED} 由调用方另判，这里只看裁决与放行。
     * 红线未被放行即不可收录，且这是**过滤**而不是构建失败（design §6.2）。
     */
    public boolean isIndexable(PluginScanVerdict verdict, boolean waived) {
        if (verdict == null) {
            return false;
        }
        if (verdict == PluginScanVerdict.RED) {
            return waived;
        }
        return true;
    }

    /**
     * 是否需要生成"披露"材料。v2.20 ② 之后披露只在治理侧与提交者视图出现，
     * 用户侧零披露，因此这里只表达"存在需要治理侧查看的能力/红线"。
     */
    public boolean requiresDisclosure(PluginScanVerdict verdict) {
        return verdict == PluginScanVerdict.REVIEW || verdict == PluginScanVerdict.RED;
    }

    /**
     * design §9.4 的 {@code p.patch has any override/disable} 分支。
     *
     * <p>schemaVersion 2 把该信号放在 {@code summary} 里（{@code patch} 子对象），
     * 这里只认显式的 {@code true}，字段缺失一律视为"没有覆盖"，绝不猜。
     */
    private boolean hasPatchOverride(Map<String, Object> summary) {
        if (summary == null || summary.isEmpty()) {
            return false;
        }
        if (isTrue(summary.get("patchOverride")) || isTrue(summary.get("patch_override"))) {
            return true;
        }
        Object patch = summary.get("patch");
        if (patch instanceof Map<?, ?> patchMap) {
            return isTrue(patchMap.get("override")) || isTrue(patchMap.get("disable"));
        }
        return false;
    }

    private boolean isTrue(Object value) {
        return Boolean.TRUE.equals(value) || "true".equalsIgnoreCase(Optional.ofNullable(value)
                .map(String::valueOf)
                .orElse(""));
    }

    /** 红线 code 去重排序后用于审计与放行绑定（不含证据片段）。 */
    public List<String> normalizeRedLineCodes(List<String> redLineCodes) {
        if (redLineCodes == null || redLineCodes.isEmpty()) {
            return List.of();
        }
        return redLineCodes.stream()
                .filter(code -> code != null && !code.isBlank())
                .map(String::trim)
                .distinct()
                .sorted()
                .toList();
    }
}
