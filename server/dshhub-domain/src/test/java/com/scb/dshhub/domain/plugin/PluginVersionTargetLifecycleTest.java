package com.scb.dshhub.domain.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.ScanReportStatus;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class PluginVersionTargetLifecycleTest {

    private PluginVersion newVersion() {
        return PluginVersion.newSubmission(1L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "author");
    }

    @Test
    void scanFailureCanRetryWithoutBecomingAReviewDecision() {
        PluginVersion version = newVersion();
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.DRAFT);
        int firstAttempt = version.beginScan();
        version.failScan(firstAttempt);
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCAN_FAILED);
        int secondAttempt = version.beginScan();
        version.attachScanReport(9L, PluginScanVerdict.CLEAR);
        assertThatThrownBy(() -> version.finishScan(firstAttempt, true))
                .isInstanceOf(DomainConflictException.class);
        version.finishScan(secondAttempt, true);
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
    }

    @Test
    void scanLeaseExpiryStartsANewAttemptAndFencesTheOldResult() {
        PluginVersion version = newVersion();
        Instant now = Instant.parse("2026-12-06T00:00:00Z");
        int first = version.claimScan(now, Duration.ofMinutes(5), "worker-1");
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCANNING);
        assertThatThrownBy(() -> version.claimScan(now.plusSeconds(1), Duration.ofMinutes(5), "worker-2"))
                .isInstanceOf(DomainConflictException.class);

        int second = version.claimScan(now.plus(Duration.ofMinutes(5)), Duration.ofMinutes(5), "worker-2");
        assertThat(second).isEqualTo(first + 1);
        assertThatThrownBy(() -> version.failScan(first)).isInstanceOf(DomainConflictException.class);
        version.scheduleScanRetry(second, now.plus(Duration.ofMinutes(7)));
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCAN_FAILED);
        assertThat(version.getScanLeaseOwner()).isNull();
        assertThat(version.getScanNextAttemptAt()).isEqualTo(now.plus(Duration.ofMinutes(7)));
        assertThatThrownBy(() -> version.claimScan(now.plus(Duration.ofMinutes(6)),
                Duration.ofMinutes(5), "worker-3")).isInstanceOf(DomainConflictException.class);
        assertThat(version.claimScan(now.plus(Duration.ofMinutes(7)),
                Duration.ofMinutes(5), "worker-3")).isEqualTo(second + 1);
    }

    @Test
    void redLineStaysUploadedAndBlocksPublication() {
        PluginVersion version = newVersion();
        int attempt = version.beginScan();
        version.attachScanReport(9L, PluginScanVerdict.RED);
        version.finishScan(attempt, true);
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.UPLOADED);
        assertThatThrownBy(version::queueInternalPublication)
                .isInstanceOf(DomainConflictException.class);
        version.markWaivedRed();
        version.queueInternalPublication();
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
    }

    @Test
    void publicationFailureRequiresExplicitRetry() {
        PluginVersion version = newVersion();
        int attempt = version.beginScan();
        version.attachScanReport(9L, PluginScanVerdict.CLEAR);
        version.finishScan(attempt, false);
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
    void waivedRedCanBeIndexedOnlyAfterItIsPublished() {
        PluginVersion version = newVersion();
        int attempt = version.beginScan();
        version.attachScanReport(9L, PluginScanVerdict.RED);
        version.finishScan(attempt, false);
        assertThat(version.isIndexable()).isFalse();
        version.markWaivedRed();
        version.queueInternalPublication();
        version.markPublished(Instant.ofEpochMilli(123L));
        assertThat(version.isIndexable()).isTrue();
    }

    @Test
    void versionOwnedReportCarriesOnlyTheVersionId() {
        PluginScanReport report = PluginScanReport.forVersion(42L, 2, ScanReportStatus.SUCCESS,
                PluginScanVerdict.RED, "scanner", 1);
        assertThat(report.getPluginVersionId()).isEqualTo(42L);
        assertThat(report.getAttemptNo()).isEqualTo(2);
        assertThatThrownBy(() -> PluginScanReport.forVersion(42L, 3, ScanReportStatus.FAILED,
                PluginScanVerdict.CLEAR, "scanner", 1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
