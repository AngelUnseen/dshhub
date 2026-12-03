package com.scb.dshhub.domain.plugin.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 四裁决 fail-closed 的分支覆盖（design §9.4 / §9.5，PRD §11 验收 24/25、验收 12）。
 *
 * <p>判定只看 {@code redLines} + {@code capabilities}：本测试显式把 {@code score}/{@code band}
 * 塞进 {@code summary} 并断言结论不变，防止实现退回"按分数排序"的口径。
 */
class PluginScanDecisionTest {

    private final PluginScanDecision decision = new PluginScanDecision();

    @Test
    void redLinesPresentYieldsRedAndBlocksIndex() {
        TrustCheckReport report = TrustCheckReport.ok(null,
                List.of(),
                List.of("network.outbound"),
                Map.of("score", 10, "band", "low"),
                "fp-1", "0.2.1", 2, 12L);

        PluginScanDecision.ScanJudgement judgement = decision.judge(report);

        assertThat(judgement.outcome()).isEqualTo(PluginScanDecision.ScanOutcome.RED);
        assertThat(judgement.verdict()).isEqualTo(PluginScanVerdict.RED);
        assertThat(judgement.blocksIndex()).isTrue();
        assertThat(judgement.allowsPublication()).isFalse();
        assertThat(decision.isIndexable(PluginScanVerdict.RED, false)).isFalse();
        assertThat(decision.isIndexable(PluginScanVerdict.RED, true)).isTrue();
    }

    @Test
    void privilegedCapabilitiesWithoutRedLinesYieldReviewAndStayPublishable() {
        TrustCheckReport report = TrustCheckReport.ok(null,
                List.of("filesystem.write"),
                List.of(),
                Map.of("score", 90, "band", "high"),
                "fp-2", "0.2.1", 2, 12L);

        PluginScanDecision.ScanJudgement judgement = decision.judge(report);

        assertThat(judgement.outcome()).isEqualTo(PluginScanDecision.ScanOutcome.REVIEW);
        assertThat(judgement.verdict()).isEqualTo(PluginScanVerdict.REVIEW);
        assertThat(judgement.allowsPublication()).isTrue();
        assertThat(decision.isIndexable(PluginScanVerdict.REVIEW, false)).isTrue();
        assertThat(decision.requiresDisclosure(PluginScanVerdict.REVIEW)).isTrue();
    }

    @Test
    void emptyCapabilitiesAndRedLinesYieldClearRegardlessOfScore() {
        TrustCheckReport report = TrustCheckReport.ok(null,
                List.of(),
                List.of(),
                Map.of("score", 100, "band", "critical"),
                "fp-3", "0.2.1", 2, 12L);

        PluginScanDecision.ScanJudgement judgement = decision.judge(report);

        assertThat(judgement.outcome()).isEqualTo(PluginScanDecision.ScanOutcome.CLEAR);
        assertThat(judgement.verdict()).isEqualTo(PluginScanVerdict.CLEAR);
        assertThat(decision.requiresDisclosure(PluginScanVerdict.CLEAR)).isFalse();
    }

    @Test
    void scannerReportedErrorsYieldErrorAndAreNeverTreatedAsClear() {
        TrustCheckReport report = new TrustCheckReport(PluginScanVerdict.CLEAR, List.of(), List.of(),
                Map.of(), null, "0.2.1", 2, 5L, List.of("scanner sub-process failed"), true);

        PluginScanDecision.ScanJudgement judgement = decision.judge(report);

        assertThat(judgement.outcome()).isEqualTo(PluginScanDecision.ScanOutcome.ERROR);
        assertThat(judgement.verdict()).isNull();
        assertThat(judgement.isError()).isTrue();
        assertThat(judgement.errorCode()).isEqualTo("PLUGIN_SCAN_FAILED");
        assertThat(judgement.allowsPublication()).isFalse();
    }

    @Test
    void unsupportedSchemaVersionIsErrorWithInvalidReportCode() {
        TrustCheckReport report = TrustCheckReport.ok(PluginScanVerdict.CLEAR, List.of(), List.of(),
                Map.of(), null, "0.2.1", 3, 5L);

        PluginScanDecision.ScanJudgement judgement = decision.judge(report);

        assertThat(judgement.outcome()).isEqualTo(PluginScanDecision.ScanOutcome.ERROR);
        assertThat(judgement.errorCode()).isEqualTo("PLUGIN_SCAN_INVALID_REPORT");
        assertThat(PluginScanDecision.SUPPORTED_SCHEMA_VERSIONS).containsExactly(2);
    }

    @Test
    void missingMandatoryFieldsIsError() {
        TrustCheckReport report = TrustCheckReport.incomplete(2, "0.2.1", List.of());

        PluginScanDecision.ScanJudgement judgement = decision.judge(report);

        assertThat(judgement.outcome()).isEqualTo(PluginScanDecision.ScanOutcome.ERROR);
        assertThat(judgement.errorCode()).isEqualTo("PLUGIN_SCAN_INVALID_REPORT");
    }

    @Test
    void absentReportIsErrorRatherThanDefaultClear() {
        PluginScanDecision.ScanJudgement judgement = decision.judge(null);

        assertThat(judgement.outcome()).isEqualTo(PluginScanDecision.ScanOutcome.ERROR);
        assertThat(judgement.errorCode()).isEqualTo("PLUGIN_SCAN_FAILED");
    }

    @Test
    void patchOverrideEscalatesClearToReview() {
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(),
                Map.of("patch", Map.of("override", true)), null, "0.2.1", 2, 5L);

        assertThat(decision.judge(report).outcome()).isEqualTo(PluginScanDecision.ScanOutcome.REVIEW);
    }

    @Test
    void verdictAccessorRefusesToProjectErrorAsAStorableVerdict() {
        TrustCheckReport report = TrustCheckReport.incomplete(2, "0.2.1", List.of());

        assertThatThrownBy(() -> decision.verdict(report))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no storable verdict");
        assertThat(decision.verdict(TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                null, "0.2.1", 2, 1L))).isEqualTo(PluginScanVerdict.CLEAR);
    }

    @Test
    void redLineCodesAreDeduplicatedAndSortedWithoutEvidence() {
        List<String> normalized = decision.normalizeRedLineCodes(
                java.util.Arrays.asList("b.code", "a.code", "b.code", " ", null));

        assertThat(normalized).containsExactly("a.code", "b.code");
    }
}
