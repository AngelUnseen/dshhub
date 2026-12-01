package com.iflytek.dshhub.task.plugin;

import com.iflytek.dshhub.domain.plugin.NpmRegistryPort;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginScanAdapterException;
import com.iflytek.dshhub.domain.plugin.PluginScanDecision;
import com.iflytek.dshhub.domain.plugin.PluginSubmission;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRetryPolicy;
import com.iflytek.dshhub.domain.plugin.TrustCheckReport;
import com.iflytek.dshhub.service.plugin.PluginPackageMaterializer;
import com.iflytek.dshhub.service.plugin.PluginSubmissionStateService;
import com.iflytek.dshhub.service.plugin.StagedPackage;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 提交状态机的执行者（design §4.2）。
 *
 * <p>循环是"认领一批 → 逐条处理"：认领在一个短事务里用 {@code FOR UPDATE SKIP LOCKED} + 租约完成，
 * 处理阶段的长网络调用（下载 / 扫描 / 代发）不在事务内。
 *
 * <p>分流严格按 design §5.2/§5.3：{@code RED} 不建版本；{@code REVIEW | CLEAR} 才建版本；
 * 需审核空间停 {@code REVIEW_PENDING}；免审 + npm 直接 {@code LISTED}；免审 + 上传型来源进
 * {@code PUBLISHING} 再由代发结果决定 {@code LISTED} 或 {@code PUBLISH_FAILED}。
 */
@Component
@ConditionalOnProperty(prefix = "dshhub.plugin.submission", name = "worker-enabled",
        havingValue = "true", matchIfMissing = true)
public class PluginSubmissionWorker {

    private static final Logger log = LoggerFactory.getLogger(PluginSubmissionWorker.class);

    private final PluginSubmissionStateService state;
    private final PluginPackageMaterializer materializer;
    private final com.iflytek.dshhub.domain.plugin.PluginTrustScanPort scanPort;
    private final PluginScanDecision scanDecision;
    private final NpmRegistryPort npmRegistry;
    private final PluginSubmissionRetryPolicy retryPolicy;
    private final int batchSize;
    private final String owner;

    public PluginSubmissionWorker(PluginSubmissionStateService state,
                                  PluginPackageMaterializer materializer,
                                  com.iflytek.dshhub.domain.plugin.PluginTrustScanPort scanPort,
                                  PluginScanDecision scanDecision,
                                  NpmRegistryPort npmRegistry,
                                  PluginSubmissionRetryPolicy retryPolicy,
                                  @Value("${dshhub.plugin.submission.batch-size:20}") int batchSize) {
        this.state = state;
        this.materializer = materializer;
        this.scanPort = scanPort;
        this.scanDecision = scanDecision;
        this.npmRegistry = npmRegistry;
        this.retryPolicy = retryPolicy;
        this.batchSize = Math.max(batchSize, 1);
        this.owner = ownerId();
    }

    /**
     * 轮询一批可派发的提交。
     *
     * <p>{@code scheduler} 指向 {@link com.iflytek.dshhub.config.PluginSubmissionSchedulingConfig#SCHEDULER_BEAN_NAME}：
     * 这批工作会在调度线程里停留数十分钟（下载 + 扫描），必须与技能扫描派发等既有
     * {@code @Scheduled} 分池，否则会把默认单线程调度池饿死。
     */
    @Scheduled(fixedDelayString = "${dshhub.plugin.submission.interval-ms:5000}",
            scheduler = com.iflytek.dshhub.config.PluginSubmissionSchedulingConfig.SCHEDULER_BEAN_NAME)
    public void runOnce() {
        List<PluginSubmission> claimed;
        try {
            claimed = state.claimBatch(owner, batchSize);
        } catch (RuntimeException e) {
            log.warn("Failed to claim plugin submissions: {}", e.getClass().getSimpleName());
            return;
        }
        for (PluginSubmission submission : claimed) {
            try {
                process(submission);
            } catch (RuntimeException e) {
                log.error("Plugin submission processing failed: submissionId={}, errorType={}",
                        submission.getId(), e.getClass().getSimpleName());
            }
        }
    }

    /**
     * 处理一条已认领的提交。可测试的边界：所有持久化都走 {@link PluginSubmissionStateService}，
     * 所有网络都走端口，因此单测可以完全用替身驱动全链路。
     */
    public void process(PluginSubmission claimed) {
        Long submissionId = claimed.getId();
        PluginSubmission submission = state.load(submissionId);
        if (submission == null) {
            return;
        }
        // 幂等收敛：同 name@version 已经成功上架过（重复投递），本次不再造第二条版本行。
        if (state.findListed(submission.getPackageName(), submission.getVersion())
                .filter(listed -> !listed.getId().equals(submissionId))
                .isPresent() && state.convergeToListed(submissionId)) {
            log.info("Plugin submission converged onto an already listed version: submissionId={}",
                    submissionId);
            return;
        }

        state.markMaterialising(submissionId);
        StagedPackage staged;
        try {
            staged = materializer.materialize(submission);
        } catch (PluginApiException e) {
            handleTerminal(submissionId, e, claimed.getAttemptCount());
            return;
        } catch (PluginScanAdapterException e) {
            handleScanFailure(submissionId, e, claimed.getAttemptCount());
            return;
        } catch (RuntimeException e) {
            handleUnexpected(submissionId, e, claimed.getAttemptCount());
            return;
        }

        Path workDir = staged.tarballPath() == null ? null : staged.tarballPath().getParent();
        try {
            state.markScanning(submissionId, staged);
            TrustCheckReport report;
            try {
                report = scanPort.scan(staged.tarballPath(), staged.packageName(), staged.version(),
                        com.iflytek.dshhub.domain.plugin.PluginScanSpec.npm(
                                staged.packageName(), staged.version()));
            } catch (PluginScanAdapterException e) {
                handleScanFailure(submissionId, e, claimed.getAttemptCount());
                return;
            }
            PluginScanDecision.ScanJudgement judgement = scanDecision.judge(report);
            Long reportId = state.saveReport(submissionId, report, judgement, staged.sha512(),
                    (int) Math.min(report.durationMs(), Integer.MAX_VALUE));
            distribute(submission, staged, report, judgement, reportId, claimed.getAttemptCount());
        } catch (PluginApiException e) {
            handleTerminal(submissionId, e, claimed.getAttemptCount());
        } catch (DataIntegrityViolationException e) {
            // uq_plugin_version 撞库：说明这条 name@version 已经上架过，收敛而不是报错。
            if (!state.convergeToListed(submissionId)) {
                handleUnexpected(submissionId, e, claimed.getAttemptCount());
            }
        } catch (RuntimeException e) {
            handleUnexpected(submissionId, e, claimed.getAttemptCount());
        } finally {
            if (workDir != null) {
                materializer.cleanup(workDir);
            }
        }
    }

    private void distribute(PluginSubmission submission, StagedPackage staged, TrustCheckReport report,
                            PluginScanDecision.ScanJudgement judgement, Long reportId, int attemptCount) {
        Long submissionId = submission.getId();
        if (judgement.isError()) {
            retryOrTerminal(submissionId, judgement.errorCode(),
                    judgement.errorDetail(), attemptCount, true);
            return;
        }
        boolean waived = false;
        if (judgement.isRed()) {
            waived = state.hasEffectiveWaiver(submission, report.fingerprint());
            if (!waived) {
                state.markScanRed(submissionId, reportId, PluginScanDecision.RED_LINE_CODE, judgement);
                return;
            }
        }
        boolean requiresReview = state.isReviewRequired(submission.getNamespaceId());
        boolean listed = state.markScanPassed(submissionId, staged, reportId, judgement, waived, requiresReview);
        if (listed) {
            return;
        }
        if (!requiresReview && submission.getSource().requiresPublication()) {
            publish(submissionId, staged, judgement, waived, reportId);
        }
    }

    private void publish(Long submissionId, StagedPackage staged,
                         PluginScanDecision.ScanJudgement judgement, boolean waived, Long reportId) {
        try {
            npmRegistry.publish(staged.tarballPath(), staged.packageName(), staged.version());
            state.markPublishedAfterUpload(submissionId, staged, reportId, judgement, waived);
        } catch (PluginApiException e) {
            // 私服行为未裁决（Q1）：不重试、不静默通过，直接落 PUBLISH_FAILED 并保留审核结论。
            state.markPublishFailed(submissionId, "PLUGIN_NPM_REGISTRY_PUBLISH_FAILED",
                    e.i18nKey(), false);
        } catch (RuntimeException e) {
            state.markPublishFailed(submissionId, "PLUGIN_NPM_REGISTRY_PUBLISH_FAILED",
                    "plugin.error.registryPublishFailed", false);
        }
    }

    private void handleScanFailure(Long submissionId, PluginScanAdapterException error, int attemptCount) {
        if (error.isRetryable()) {
            retryOrTerminal(submissionId, error.errorCode(), safeMessage(error), attemptCount, true);
            return;
        }
        retryOrTerminal(submissionId, error.errorCode(), safeMessage(error), attemptCount, false);
    }

    private void retryOrTerminal(Long submissionId, String errorCode, String detail, int attemptCount,
                                 boolean retryable) {
        if (retryable && !retryPolicy.exhausted(attemptCount)) {
            Duration delay = retryPolicy.backoff(attemptCount);
            state.retryLater(submissionId, delay, errorCode);
            log.warn("Plugin submission will retry: submissionId={}, attempt={}, delay={}",
                    submissionId, attemptCount, delay);
            return;
        }
        state.failTerminal(submissionId, errorCode, detail);
        log.warn("Plugin submission ended in a terminal state: submissionId={}, errorCode={}",
                submissionId, errorCode);
    }

    private void handleTerminal(Long submissionId, PluginApiException error, int attemptCount) {
        state.saveFailureReport(submissionId, error.errorCode(), error.i18nKey(), attemptCount);
        state.failTerminal(submissionId, error.errorCode(), error.i18nKey());
    }

    private void handleUnexpected(Long submissionId, RuntimeException error, int attemptCount) {
        retryOrTerminal(submissionId, PluginScanDecision.SCAN_FAILED_CODE,
                error.getClass().getSimpleName(), attemptCount, true);
    }

    private String safeMessage(PluginScanAdapterException error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.errorCode();
        }
        return message.length() <= 200 ? message : message.substring(0, 200);
    }

    static String ownerId() {
        String runtime = ManagementFactory.getRuntimeMXBean().getName();
        String candidate = "plugin-worker:" + runtime + ":" + UUID.randomUUID();
        return candidate.length() <= 64 ? candidate : candidate.substring(0, 64);
    }
}
