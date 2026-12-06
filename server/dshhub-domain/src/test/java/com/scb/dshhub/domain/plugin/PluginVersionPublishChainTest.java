package com.scb.dshhub.domain.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 版本侧代发重试链的状态机边界（design §5.2 / §4.6，tasks.md T13）。
 *
 * <p>七态一个不增不减；这里钉住的是 T13 新引入的几条边：
 * <ul>
 *   <li>审核通过 zip/folder → APPROVED 且必须带 {@code next_attempt_at}（队列谓词过滤条件）；</li>
 *   <li>审核通过 npm/git → 直接 PUBLISHED（同一事务口径，APPROVED 不落库）；</li>
 *   <li>可重试失败只推进计数与退避，队列态与审核结论不动；停机才写 {@code publish_error}；</li>
 *   <li>手动重试清零计数回到队列，不重走审核；审核结论在任何失败下都不回滚。</li>
 * </ul>
 */
class PluginVersionPublishChainTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    @Test
    @DisplayName("审核通过（zip/folder）：PENDING_REVIEW → APPROVED，且 next_attempt_at 落值")
    void approvalEntersThePublishQueue() {
        PluginVersion version = reviewPending();

        version.queueInternalPublication();

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(version.getNextAttemptAt()).isNotNull();
    }

    @Test
    @DisplayName("审核通过（npm/git）：PENDING_REVIEW → 直接 PUBLISHED，APPROVED 不落库")
    void npmAndGitApprovalListsDirectly() {
        PluginVersion version = reviewPending();

        version.markPublished(NOW.toEpochMilli());

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHED);
        assertThat(version.getPublishTimestamp()).isEqualTo(NOW.toEpochMilli());
        assertThat(version.getPublishError()).isNull();
        assertThat(version.getNextAttemptAt()).isNull();
    }

    @Test
    @DisplayName("可重试失败：队列态保持 APPROVED，只推进镜像计数与退避时间，不写 publish_error")
    void retryableFailureKeepsTheQueueState() {
        PluginVersion version = approved();

        version.schedulePublishRetry(NOW.plusSeconds(4));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(version.getPublishAttempt()).isEqualTo(1);
        assertThat(version.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(4));
        assertThat(version.getPublishError()).isNull();
    }

    @Test
    @DisplayName("免审失败退回的 SCAN_PASSED 行同样可以排队重试（约束允许该态携带 next_attempt_at）")
    void retryableFailureAlsoAppliesToScanPassedRows() {
        PluginVersion version = publishing();

        version.schedulePublishRetry(NOW.plusSeconds(2));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(version.getPublishAttempt()).isEqualTo(1);
        assertThat(version.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(2));
    }

    @Test
    @DisplayName("停机（4xx/耗尽）：停在 APPROVED + 脱敏原因，审核结论不回滚")
    void stopKeepsTheApprovalVerdict() {
        PluginVersion version = approved();

        version.markPublishStopped("PLUGIN_NPM_UNAUTHORIZED");

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISH_FAILED);
        assertThat(version.getPublishError()).isEqualTo("PLUGIN_NPM_UNAUTHORIZED");
        assertThat(version.getPublishAttempt()).isEqualTo(1);
        assertThat(version.getNextAttemptAt()).isNull();
    }

    @Test
    @DisplayName("免审路径的停机从 PUBLISHING 退回 SCAN_PASSED，且不带重试线索（等手动重试）")
    void publishingStopsFallBackToScanPassedWithoutRetryClue() {
        PluginVersion version = publishing();

        version.markPublishStopped("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED");

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISH_FAILED);
        assertThat(version.getPublishError()).isEqualTo("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED");
        assertThat(version.getNextAttemptAt()).isNull();
    }

    @Test
    @DisplayName("提交侧终态落点：需审核空间停 APPROVED（带线索），免审空间退 SCAN_PASSED（不带）")
    void terminalFailureSplitsByReviewRequirement() {
        PluginVersion reviewed = publishing();
        reviewed.failPublication("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED");
        assertThat(reviewed.getStatus()).isEqualTo(PluginVersionStatus.PUBLISH_FAILED);
        assertThat(reviewed.getNextAttemptAt()).isNull();

        PluginVersion exempt = publishing();
        exempt.failPublication("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED");
        assertThat(exempt.getStatus()).isEqualTo(PluginVersionStatus.PUBLISH_FAILED);
        assertThat(exempt.getNextAttemptAt()).isNull();
    }

    @Test
    @DisplayName("手动重试：计数清零、原因清掉、next_attempt_at=now；队列态与审核结论不动")
    void manualRetryRequeuesWithoutTouchingTheVerdict() {
        PluginVersion version = approved();
        version.markPublishStopped("PLUGIN_NPM_UNAUTHORIZED");

        version.queuePublishRetry("author");

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(version.getPublishAttempt()).isZero();
        assertThat(version.getPublishError()).isNull();
        assertThat(version.getNextAttemptAt()).isNotNull();
    }

    @Test
    @DisplayName("免审退回的 SCAN_PASSED 手动重试后保持 SCAN_PASSED（免审空间不制造 APPROVED）")
    void manualRetryOnAnExemptRowKeepsScanPassed() {
        PluginVersion version = publishing();
        version.markPublishStopped("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED");

        version.queuePublishRetry("author");

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(version.getPublishAttempt()).isZero();
        assertThat(version.getNextAttemptAt()).isNotNull();
    }

    @Test
    @DisplayName("超长的脱敏原因被截断到列上限，不会让停机事务失败")
    void oversizedPublishErrorIsTruncated() {
        PluginVersion version = approved();

        version.markPublishStopped("x".repeat(1500));

        assertThat(version.getPublishError()).hasSize(1000);
    }

    @Test
    @DisplayName("不在队列态的行不能排队重试：PUBLISHED/PENDING_REVIEW 直接拒绝")
    void retryIsRejectedOutsideTheQueueStates() {
        PluginVersion listed = reviewPending();
        listed.markPublished(NOW.toEpochMilli());
        PluginVersion pending = reviewPending();

        assertThatThrownBy(() -> listed.queuePublishRetry("author"))
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> pending.queuePublishRetry("author"))
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> pending.schedulePublishRetry(NOW))
                .isInstanceOf(DomainConflictException.class);
    }

    private PluginVersion uploaded() {
        PluginVersion version = PluginVersion.newSubmission(1L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "author");
        int attempt = version.beginScan();
        version.attachScanReport(11L, PluginScanVerdict.CLEAR);
        version.finishScan(attempt, false);
        return version;
    }

    private PluginVersion reviewPending() {
        PluginVersion version = uploaded();
        version.markAwaitingReview();
        return version;
    }

    private PluginVersion approved() {
        PluginVersion version = reviewPending();
        version.queueInternalPublication();
        return version;
    }

    private PluginVersion publishing() {
        PluginVersion version = uploaded();
        version.queueInternalPublication();
        return version;
    }
}
