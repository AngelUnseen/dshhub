package com.scb.dshhub.domain.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * 版本状态机里与扫描相关的那一段。
 *
 * <p>扫描轮次、租约、重试与裁决都已迁到 {@code security_audit} / {@code scan_task_outbox}，
 * 版本行只剩"进 SCANNING / 出 SCANNING"两个动作，与技能侧同形。
 */
class PluginVersionTargetLifecycleTest {

    private PluginVersion newVersion() {
        return PluginVersion.newSubmission(1L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "author");
    }

    @Test
    void scanFailureIsTerminalUntilTheVersionReentersScanning() {
        PluginVersion version = newVersion();
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.DRAFT);

        version.beginScan();
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCANNING);

        version.failScan();
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCAN_FAILED);

        // 重扫入口与技能侧一致：SCAN_FAILED 可以重新进入 SCANNING。
        version.beginScan();
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCANNING);
    }

    @Test
    void aCompletedScanWithoutReviewLeavesTheVersionUploaded() {
        PluginVersion version = newVersion();
        version.beginScan();

        version.completeScan(false);

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.UPLOADED);
    }

    @Test
    void aCompletedScanThatNeedsReviewEntersTheQueue() {
        PluginVersion version = newVersion();
        version.beginScan();

        version.completeScan(true);

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
    }

    @Test
    void scanCompletionOutsideScanningIsRejected() {
        PluginVersion version = newVersion();
        assertThatThrownBy(() -> version.completeScan(false))
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(version::failScan)
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    void aRedLineVerdictNoLongerBlocksPublication() {
        // 扫描结论只进审计：待审版本可以直接进代发队列，没有任何裁决闸门。
        PluginVersion version = newVersion();
        version.setStatus(PluginVersionStatus.PENDING_REVIEW);

        version.queueInternalPublication();

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
    }

    @Test
    void publicationFailureRequiresExplicitRetry() {
        PluginVersion version = newVersion();
        version.setStatus(PluginVersionStatus.UPLOADED);
        version.queueInternalPublication();
        version.failPublication("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED");
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISH_FAILED);
        assertThat(version.getNextAttemptAt()).isNull();
        version.queueInternalPublication();
        version.markPublished(Instant.ofEpochMilli(123L));
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHED);
        assertThat(version.getPublishError()).isNull();
    }

    @Test
    void onlyAPublishedVersionIsIndexable() {
        PluginVersion version = newVersion();
        version.setStatus(PluginVersionStatus.UPLOADED);
        assertThat(version.isIndexable()).isFalse();

        version.queueInternalPublication();
        version.markPublished(Instant.ofEpochMilli(123L));

        assertThat(version.isIndexable()).isTrue();
    }
}
