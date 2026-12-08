package com.scb.dshhub.task.plugin;

import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginScanSpec;
import com.scb.dshhub.domain.plugin.scan.PluginTrustScanPort;
import com.scb.dshhub.domain.plugin.scan.TrustCheckReport;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.service.plugin.PluginPackageMaterializer;
import com.scb.dshhub.service.plugin.PluginVersionStateService;
import com.scb.dshhub.service.plugin.StagedPackage;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Version-owned scan orchestration; every database mutation is a short service transaction. */
@Component
@ConditionalOnProperty(prefix = "dshhub.plugin.submission", name = "worker-enabled",
        havingValue = "true", matchIfMissing = true)
public class PluginVersionScanWorker {
    private static final Logger log = LoggerFactory.getLogger(PluginVersionScanWorker.class);

    private final PluginVersionStateService state;
    private final PluginPackageMaterializer materializer;
    private final PluginTrustScanPort scanner;
    private final PluginScanDecision decision;
    private final PluginSubmitRetryPolicy retryPolicy;
    private final int batchSize;
    private final String owner = PluginWorkerIdentity.ownerId();

    public PluginVersionScanWorker(PluginVersionStateService state, PluginPackageMaterializer materializer,
                                   PluginTrustScanPort scanner, PluginScanDecision decision,
                                   PluginSubmitRetryPolicy retryPolicy,
                                   @Value("${dshhub.plugin.submission.batch-size:20}") int batchSize) {
        this.state = state;
        this.materializer = materializer;
        this.scanner = scanner;
        this.decision = decision;
        this.retryPolicy = retryPolicy;
        this.batchSize = Math.max(1, batchSize);
    }

    @Scheduled(fixedDelayString = "${dshhub.plugin.submission.interval-ms:5000}",
            scheduler = com.scb.dshhub.config.PluginSubmitSchedulingConfig.SCHEDULER_BEAN_NAME)
    public void runOnce() {
        List<PluginVersion> claimed;
        try {
            claimed = state.claimVersionScanBatch(owner, batchSize);
        } catch (RuntimeException error) {
            log.warn("Failed to claim plugin version scans: {}", error.getClass().getSimpleName());
            claimed = List.of();
        }
        for (PluginVersion version : claimed) {
            try {
                process(version);
            } catch (RuntimeException error) {
                // A callback transaction can fail after the scanner returned. The lease remains
                // recoverable, and the next attempt is fenced by scan_attempt.
                log.warn("Plugin version scan will recover: versionId={}, errorType={}",
                        version.getId(), error.getClass().getSimpleName());
            }
        }
    }

    void process(PluginVersion version) {
        String packageName = state.loadPublicationPlugin(version.getPluginId()).getPackageName();
        StagedPackage staged;
        try {
            staged = materializer.materializeForScan(version, packageName);
        } catch (LocalizedDomainException error) {
            fail(version, error.errorCode(), false);
            return;
        } catch (RuntimeException error) {
            fail(version, "PLUGIN_SCAN_FAILED", true);
            return;
        }
        Path workDir = staged.tarballPath() == null ? null : staged.tarballPath().getParent();
        try {
            String scanSpec = version.getSubmissionSource() == PluginSubmitSource.GIT
                    ? PluginScanSpec.git(staged.gitUrl(), staged.gitCommit())
                    : PluginScanSpec.npm(staged.packageName(), staged.version());
            TrustCheckReport report;
            try {
                report = scanner.scan(staged.tarballPath(), staged.packageName(), staged.version(), scanSpec);
            } catch (LocalizedDomainException error) {
                // 分类由扫描适配器给出（details.retryable）；缺省按异常类型兜底，
                // 不再依赖插件专属的适配器异常类。
                fail(version, error.errorCode() == null ? PluginScanDecision.SCAN_FAILED_CODE : error.errorCode(),
                        isRetryable(error));
                return;
            } catch (RuntimeException error) {
                fail(version, "PLUGIN_SCAN_FAILED", true);
                return;
            }
            var judgement = decision.judge(report);
            if (judgement.isError()) {
                fail(version, judgement.errorCode(), true);
                return;
            }
            state.completeVersionScan(version.getId(), version.getScanAttempt(), staged, report, judgement);
        } finally {
            if (workDir != null) {
                materializer.cleanup(workDir);
            }
        }
    }

    /** 可重试标记以 {@code details.retryable} 为准；缺省时只有"依赖不可用"算可重试。 */
    private static boolean isRetryable(LocalizedDomainException error) {
        Object flag = error.details().get("retryable");
        if (flag instanceof Boolean value) {
            return value;
        }
        return error instanceof DomainUnavailableException;
    }

    private void fail(PluginVersion version, String errorCode, boolean retryable) {
        Instant retryAt = retryable && !retryPolicy.exhausted(version.getScanAttempt())
                ? Instant.now().plus(retryPolicy.backoff(version.getScanAttempt())) : null;
        try {
            state.failVersionScan(version.getId(), version.getScanAttempt(), errorCode,
                    errorCode, retryAt);
        } catch (DomainConflictException stale) {
            if (!"PLUGIN_SCAN_STALE_ATTEMPT".equals(stale.messageCode())) {
                throw stale;
            }
            log.info("Ignored stale plugin version scan failure: versionId={}", version.getId());
        }
    }
}
