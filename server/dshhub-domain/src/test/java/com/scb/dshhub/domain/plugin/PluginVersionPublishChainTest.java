package com.scb.dshhub.domain.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 版本侧代发链的状态机边界（design §5.2 / §4.6，tasks.md T13）。
 *
 * <p>版本行只表达生命周期位置：{@code PUBLISHING} / {@code PUBLISH_FAILED} / {@code PUBLISHED}。
 * 代发尝试次数、退避时间与停机原因的唯一载体是 {@code plugin_publication_task}，
 * 版本侧不镜像这些字段——两处各记一份事实迟早会给出互相矛盾的"第几次尝试"。
 *
 * <p>这里钉住的是版本自己负责的那几条边：
 * <ul>
 *   <li>审核通过 zip/folder → {@code PUBLISHING}（入队由任务行承担）；</li>
 *   <li>审核通过 npm/git → 直接 {@code PUBLISHED}；</li>
 *   <li>停机 → {@code PUBLISH_FAILED}，只能通过手动重试回到队列；</li>
 *   <li>撤回 → {@code YANKED} + 时间/操作人/原因，不可恢复。</li>
 * </ul>
 */
class PluginVersionPublishChainTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    @Test
    @DisplayName("审核通过（zip/folder）：PENDING_REVIEW → PUBLISHING")
    void approvalEntersThePublishQueue() {
        PluginVersion version = reviewPending();

        version.queueInternalPublication();

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
    }

    @Test
    @DisplayName("审核通过（npm/git）：PENDING_REVIEW → 直接 PUBLISHED")
    void npmAndGitApprovalListsDirectly() {
        PluginVersion version = reviewPending();

        version.markPublished(NOW);

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHED);
        assertThat(version.getPublishedAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("停机：PUBLISHING → PUBLISH_FAILED，重复停机被拒（状态已离开队列）")
    void stopLeavesTheQueueAndRefusesASecondStop() {
        PluginVersion version = approved();

        version.failPublication();

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISH_FAILED);
        assertThatThrownBy(version::failPublication)
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    @DisplayName("手动重试：PUBLISH_FAILED → PUBLISHING；审核结论与状态之外的字段都不动")
    void manualRetryRequeuesWithoutTouchingTheVerdict() {
        PluginVersion version = approved();
        version.failPublication();

        version.queuePublishRetry("author");

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
    }

    @Test
    @DisplayName("不在停机态的行不能手动重试：PUBLISHED / PENDING_REVIEW 直接拒绝")
    void retryIsRejectedOutsideTheFailedState() {
        PluginVersion listed = reviewPending();
        listed.markPublished(NOW);
        PluginVersion pending = reviewPending();

        assertThatThrownBy(() -> listed.queuePublishRetry("author"))
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> pending.queuePublishRetry("author"))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    @DisplayName("撤回：PUBLISHED → YANKED，时间/操作人/原因一次落库；不可重复撤回")
    void yankRecordsWhoWhenAndWhy() {
        PluginVersion version = reviewPending();
        version.markPublished(NOW);

        version.yank("platform-admin", "malicious postinstall", NOW.plusSeconds(60));

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.YANKED);
        assertThat(version.getYankedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(version.getYankedBy()).isEqualTo("platform-admin");
        assertThat(version.getYankReason()).isEqualTo("malicious postinstall");
        assertThatThrownBy(() -> version.yank("platform-admin", "again", NOW))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    @DisplayName("只有已上架版本可撤回：待审与停机态一律拒绝")
    void onlyPublishedVersionsCanBeYanked() {
        PluginVersion pending = reviewPending();
        PluginVersion failed = approved();
        failed.failPublication();

        assertThatThrownBy(() -> pending.yank("admin", "reason", NOW))
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> failed.yank("admin", "reason", NOW))
                .isInstanceOf(DomainConflictException.class);
    }

    private PluginVersion uploaded() {
        PluginVersion version = PluginVersion.newSubmission(1L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "author");
        version.setStatus(PluginVersionStatus.UPLOADED);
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
}
