package com.scb.dshhub.domain.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.submit.PluginSubmissionRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmissionSource;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * {@code plugin_submission} 状态机（design §5.3）：每个终态至少一条迁移测试，
 * 并覆盖 lease 认领、可重试回退与不可重试终态。
 */
class PluginSubmissionStateMachineTest {

    private static final Duration LEASE = Duration.ofMinutes(5);

    /**
     * 每个用例自己的"此刻"基准，取自被测实体构造时写入的 {@code nextAttemptAt}。
     *
     * <p>这里刻意<b>不</b>把基准写死成一个日历时刻：{@link PluginSubmission} 的构造器用
     * {@code Instant.now(systemUTC)} 初始化 {@code nextAttemptAt}，而 {@code claim} 的第一道闸是
     * {@code nextAttemptAt.isAfter(now)}。基准一旦是写死的日历时刻，墙钟越过那一刻后所有首跳都会
     * 静默返回 {@code false}——测试不会报"代码坏了"，只会报"期望 true 实际 false"，最后变成一条
     * 定时炸弹而不是回归保护。取实体自己的 {@code nextAttemptAt} 作基准，等于取"它刚被造出来的那一瞬"，
     * 与被测代码共用同一个时间来源，与宿主墙钟无关。
     */
    private Instant now;

    @Test
    void npmSubmissionWithoutReviewWalksToListed() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);

        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.RECEIVED);
        assertThat(submission.claim(now, LEASE, "host:1:a")).isTrue();
        submission.toMaterializing();
        submission.toScanning();
        submission.attachScanReport(11L, PluginScanVerdict.CLEAR);
        submission.toPublished(21L, 31L);

        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.LISTED);
        assertThat(submission.isTerminal()).isTrue();
        assertThat(submission.getFinishedAt()).isNotNull();
        assertThat(submission.getLeaseUntil()).isNull();
        assertThat(submission.getPluginId()).isEqualTo(21L);
        assertThat(submission.getPluginVersionId()).isEqualTo(31L);
        assertThat(submission.getVerdict()).isEqualTo(PluginScanVerdict.CLEAR);
    }

    @Test
    void uploadSourceEntersPublishingBeforeListed() {
        PluginSubmission submission = submission(PluginSubmissionSource.ZIP);
        submission.claim(now, LEASE, "host:1:a");
        submission.toMaterializing();
        submission.toScanning();
        submission.attachScanReport(12L, PluginScanVerdict.REVIEW);
        submission.toPublishing(22L, 32L);

        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.PUBLISHING);
        assertThat(submission.getPluginVersionId()).isEqualTo(32L);

        submission.toPublished(22L, 32L);
        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.LISTED);
    }

    @Test
    void reviewRequiredSpaceStopsAtReviewPending() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        submission.claim(now, LEASE, "host:1:a");
        submission.toMaterializing();
        submission.toScanning();
        submission.attachScanReport(13L, PluginScanVerdict.CLEAR);
        submission.toReviewPending(23L, 33L);

        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.REVIEW_PENDING);
        assertThat(submission.isTerminal()).isFalse();
        assertThat(PluginSubmissionStatus.REVIEW_PENDING.isInFlight()).isTrue();
    }

    @Test
    void redLineTerminalKeepsReportButNoPluginVersion() {
        PluginSubmission submission = scanning();

        submission.toScanRed(14L, "PLUGIN_SCAN_RED_LINE");

        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.SCAN_RED);
        assertThat(submission.getScanReportId()).isEqualTo(14L);
        assertThat(submission.getVerdict()).isEqualTo(PluginScanVerdict.RED);
        assertThat(submission.getPluginId()).isNull();
        assertThat(submission.getPluginVersionId()).isNull();
        assertThat(submission.isTerminal()).isFalse();
        assertThat(PluginSubmissionStatus.SCAN_RED.isInFlight()).isFalse();
    }

    @Test
    void unparsableReportEndsInScanFailed() {
        PluginSubmission submission = scanning();

        submission.failTerminal(PluginScanDecision.INVALID_REPORT_CODE, "unsupported schema version");

        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.SCAN_FAILED);
        assertThat(submission.getErrorCode()).isEqualTo("PLUGIN_SCAN_INVALID_REPORT");
        assertThat(submission.isTerminal()).isTrue();
    }

    @Test
    void retryExhaustionEndsInScanFailedWithStableCode() {
        PluginSubmissionRetryPolicy policy = PluginSubmissionRetryPolicy.defaults();
        PluginSubmission submission = scanning();

        submission.failTerminal(PluginScanDecision.SCAN_FAILED_CODE, "scanner unavailable");

        assertThat(policy.exhausted(PluginSubmissionRetryPolicy.DEFAULT_MAX_ATTEMPTS)).isTrue();
        assertThat(policy.exhausted(1)).isFalse();
        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.SCAN_FAILED);
        assertThat(submission.isTerminal()).isTrue();
    }

    @Test
    void materialisationMismatchEndsInValidationFailed() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        submission.claim(now, LEASE, "host:1:a");
        submission.toMaterializing();

        submission.failTerminal("PLUGIN_VALIDATION_NAME_MISMATCH", "package name differs from declaration");

        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.VALIDATION_FAILED);
        assertThat(submission.isTerminal()).isTrue();
    }

    @Test
    void publicationFailureEndsInPublishFailed() {
        PluginSubmission submission = submission(PluginSubmissionSource.ZIP);
        submission.claim(now, LEASE, "host:1:a");
        submission.toMaterializing();
        submission.toScanning();
        submission.toPublishing(24L, 34L);

        submission.failTerminal("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED", "registry rejected the upload");

        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.PUBLISH_FAILED);
        assertThat(submission.isTerminal()).isTrue();
    }

    @Test
    void reviewRejectionIsTerminal() {
        PluginSubmission submission = submission(PluginSubmissionSource.ZIP);
        submission.claim(now, LEASE, "host:1:a");
        submission.toMaterializing();
        submission.toScanning();
        submission.toReviewPending(25L, 35L);

        submission.toReviewRejected("PLUGIN_REVIEW_REJECTED");

        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.REVIEW_REJECTED);
        assertThat(submission.isTerminal()).isTrue();
    }

    @Test
    void cancelIsTerminalAndRejectedFromTerminalStates() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        submission.toCanceled("PLUGIN_SUBMISSION_CANCELED");

        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.CANCELED);
        assertThat(submission.isTerminal()).isTrue();
        assertThatThrownBy(() -> submission.toCanceled("PLUGIN_SUBMISSION_CANCELED"))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    void retryableFailureReturnsToReceivedWithBackoffAndReleasesLease() {
        PluginSubmission submission = scanning();

        submission.retryLater(now, Duration.ofSeconds(8), PluginScanDecision.SCAN_FAILED_CODE);

        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.RECEIVED);
        assertThat(submission.getNextAttemptAt()).isEqualTo(now.plusSeconds(8));
        assertThat(submission.getLeaseUntil()).isNull();
        assertThat(submission.getLeaseOwner()).isNull();
        assertThat(submission.claim(now, LEASE, "host:1:b")).isFalse();
        assertThat(submission.claim(now.plusSeconds(8), LEASE, "host:1:b")).isTrue();
        assertThat(submission.getAttemptCount()).isEqualTo(2);
    }

    @Test
    void leasePreventsDoubleClaim() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);

        assertThat(submission.claim(now, LEASE, "host:1:a")).isTrue();
        assertThat(submission.claim(now.plusSeconds(1), LEASE, "host:1:b")).isFalse();
        assertThat(submission.claim(now.plus(LEASE).plusSeconds(1), LEASE, "host:1:b")).isTrue();
    }

    @Test
    void illegalTransitionIsRejected() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);

        assertThatThrownBy(submission::toScanning)
                .isInstanceOf(DomainConflictException.class);
    }

    private PluginSubmission scanning() {
        PluginSubmission submission = submission(PluginSubmissionSource.NPM);
        submission.claim(now, LEASE, "host:1:a");
        submission.toMaterializing();
        submission.toScanning();
        return submission;
    }

    private PluginSubmission submission(PluginSubmissionSource source) {
        PluginSubmission submission =
                new PluginSubmission(7L, "author-1", source, "@team/bar", "1.0.0");
        // 基准取实体构造时写入的 nextAttemptAt，而不是任何写死的日历时刻。
        this.now = submission.getNextAttemptAt();
        return submission;
    }
}
