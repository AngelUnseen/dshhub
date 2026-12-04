package com.scb.dshhub.task.plugin;

import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.scan.PluginScanAdapterException;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.scan.TrustCheckReport;
import com.scb.dshhub.service.plugin.PluginPackageMaterializer;
import com.scb.dshhub.service.plugin.PluginSubmitStateService;
import com.scb.dshhub.service.plugin.StagedPackage;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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
 * 需审核空间停 {@code PENDING_REVIEW}；免审 + npm 直接 {@code PUBLISHED}；免审 + 上传型来源进
 * {@code PUBLISHING} 再由代发结果决定 {@code PUBLISHED} 或 {@code PUBLISH_FAILED}。
 */
@Component
@ConditionalOnProperty(prefix = "dshhub.plugin.submission", name = "worker-enabled",
        havingValue = "true", matchIfMissing = true)
public class PluginSubmitWorker {

    private static final Logger log = LoggerFactory.getLogger(PluginSubmitWorker.class);

    private final PluginSubmitStateService state;
    private final PluginPackageMaterializer materializer;
    private final com.scb.dshhub.domain.plugin.scan.PluginTrustScanPort scanPort;
    private final PluginScanDecision scanDecision;
    private final NpmRegistryPort npmRegistry;
    private final PluginSubmitRetryPolicy retryPolicy;
    private final int batchSize;
    private final String owner;

    public PluginSubmitWorker(PluginSubmitStateService state,
                                  PluginPackageMaterializer materializer,
                                  com.scb.dshhub.domain.plugin.scan.PluginTrustScanPort scanPort,
                                  PluginScanDecision scanDecision,
                                  NpmRegistryPort npmRegistry,
                                  PluginSubmitRetryPolicy retryPolicy,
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
     * <p>{@code scheduler} 指向 {@link com.scb.dshhub.config.PluginSubmitSchedulingConfig#SCHEDULER_BEAN_NAME}：
     * 这批工作会在调度线程里停留数十分钟（下载 + 扫描），必须与技能扫描派发等既有
     * {@code @Scheduled} 分池，否则会把默认单线程调度池饿死。
     */
    @Scheduled(fixedDelayString = "${dshhub.plugin.submission.interval-ms:5000}",
            scheduler = com.scb.dshhub.config.PluginSubmitSchedulingConfig.SCHEDULER_BEAN_NAME)
    public void runOnce() {
        List<PluginSubmit> claimed;
        try {
            claimed = state.claimBatch(owner, batchSize);
        } catch (RuntimeException e) {
            log.warn("Failed to claim plugin submissions: {}", e.getClass().getSimpleName());
            claimed = List.of();
        }
        for (PluginSubmit submission : claimed) {
            try {
                process(submission);
            } catch (RuntimeException e) {
                log.error("Plugin submission processing failed: submissionId={}, errorType={}",
                        submission.getId(), e.getClass().getSimpleName());
            }
        }
        dispatchPublishQueue();
    }

    /**
     * 代发队列（design §4.6 / tasks.md T13）：领走 {@code APPROVED}（审核通过、待上架）的
     * 上传型来源版本，把暂存包推到私服。与提交扫描共用同一个调度池与批大小。
     *
     * <p>队列里停着的行分两类，都直接跳过、留给手动重试（{@code POST .../publish RETRY}）：
     * 写了 {@code publish_error} 的（4xx 不可重试/耗尽停机）与镜像计数已达
     * {@code maxAttempts} 的。没有这两个标记的行才真正代发。
     */
    void dispatchPublishQueue() {
        List<PluginVersion> queued;
        try {
            queued = state.findPublishQueuedVersions(Instant.now(), batchSize);
        } catch (RuntimeException e) {
            log.warn("Failed to read the plugin publish queue: {}", e.getClass().getSimpleName());
            return;
        }
        for (PluginVersion version : queued) {
            try {
                publishQueuedVersion(version);
            } catch (RuntimeException e) {
                log.error("Plugin publish dispatch failed: versionId={}, errorType={}",
                        version.getId(), e.getClass().getSimpleName());
            }
        }
    }

    /**
     * 处理一条队列中的版本。幂等性由私服兜底：两个副本同时代发同一版本时，
     * 后到的会撞 {@code 409}，再按"先 view 再决定"收敛为已上架（design §4.4）。
     */
    void publishQueuedVersion(PluginVersion version) {
        if (version.getPublishError() != null
                || version.getPublishAttempt() >= retryPolicy.maxAttempts()) {
            // 停机行：审核结论不回滚，只等手动重试重新入队。
            return;
        }
        Optional<PluginSubmit> submissionOpt = state.findSubmissionByVersion(version.getId());
        if (submissionOpt.isEmpty() || !submissionOpt.get().getSource().requiresPublication()) {
            // 谓词外的防御：非上传型来源永远不该出现在队列里（npm/git 不经代发）。
            log.warn("Skipping a publish queue row without an upload-source submission: versionId={}",
                    version.getId());
            return;
        }
        PluginSubmit submission = submissionOpt.get();
        StagedPackage staged;
        try {
            staged = materializer.materialize(submission);
        } catch (PluginApiException e) {
            // 暂存包被清理/内容不一致等：不可自动修复，停机等人工介入。
            state.markQueuedVersionFailed(version.getId(), sanitized(e));
            return;
        } catch (RuntimeException e) {
            // 暂存读取属基础设施抖动：按可重试处理。
            retryOrFail(version, "PLUGIN_NPM_REGISTRY_UNREACHABLE");
            return;
        }
        try {
            npmRegistry.publish(staged.tarballPath(), staged.packageName(), staged.version());
            state.markQueuedVersionListed(version.getId(), staged);
        } catch (PluginApiException e) {
            handlePublishError(version, submission.getPackageName(), e);
        } catch (RuntimeException e) {
            retryOrFail(version, "PLUGIN_NPM_REGISTRY_UNREACHABLE");
        } finally {
            Path workDir = staged.tarballPath() == null ? null : staged.tarballPath().getParent();
            if (workDir != null) {
                materializer.cleanup(workDir);
            }
        }
    }

    private void handlePublishError(PluginVersion version, String packageName, PluginApiException e) {
        if ("PLUGIN_CONFLICT_VERSION_EXISTS".equals(e.errorCode())) {
            // Q1 幂等收敛（design §4.4）：私服对同 name@version 重复发布返回 409 时，
            // 只有 registry 的完整性值与审批记录绑定的摘要一致，才收敛为已上架。
            try {
                var metadata = npmRegistry.resolveMetadata(packageName, version.getVersion());
                String digest = version.getSha512();
                if (digest == null || !digest.matches("[0-9a-fA-F]{128}")) {
                    state.markQueuedVersionFailed(version.getId(), sanitized(e));
                    return;
                }
                String integrity = "sha512-" + java.util.Base64.getEncoder()
                        .encodeToString(java.util.HexFormat.of().parseHex(digest));
                if (!integrity.equals(metadata.shasum())) {
                    state.markQueuedVersionFailed(version.getId(), sanitized(e));
                    return;
                }
                state.markQueuedVersionListed(version.getId(), null);
            } catch (RuntimeException viewFailure) {
                state.markQueuedVersionFailed(version.getId(), sanitized(e));
            }
            return;
        }
        if (isRetryable(e)) {
            retryOrFail(version, sanitized(e));
            return;
        }
        state.markQueuedVersionFailed(version.getId(), sanitized(e));
    }

    /**
     * 可重试失败的统一落点：还没到 {@code maxAttempts} 就排下一次（2^n 退避、cap 5m）；
     * 已到就停机 + 告警。审核结论在任何分支都不回滚。
     */
    private void retryOrFail(PluginVersion version, String sanitizedErrorCode) {
        if (version.getPublishAttempt() + 1 >= retryPolicy.maxAttempts()) {
            state.markQueuedVersionFailed(version.getId(), sanitizedErrorCode);
            log.warn("Plugin publish retries exhausted; version stays unlisted until a manual retry: "
                    + "versionId={}, attempt={}", version.getId(), version.getPublishAttempt() + 1);
            return;
        }
        Instant nextAttemptAt = Instant.now().plus(retryPolicy.backoff(version.getPublishAttempt()));
        state.markQueuedVersionRetry(version.getId(), sanitizedErrorCode, nextAttemptAt);
    }

    /** 私服不可达（含网络抖动）是唯一可自动重试的家族；凭据/包体问题重发也不会变好。 */
    private static boolean isRetryable(PluginApiException e) {
        if (Boolean.TRUE.equals(e.details().get("retryable"))) {
            return true;
        }
        return "PLUGIN_NPM_REGISTRY_UNREACHABLE".equals(e.errorCode());
    }

    /** 脱敏：只落稳定错误码，绝不落私服响应体/地址/凭据等内部细节。 */
    private static String sanitized(PluginApiException e) {
        return e.errorCode();
    }

    /**
     * 处理一条已认领的提交。可测试的边界：所有持久化都走 {@link PluginSubmitStateService}，
     * 所有网络都走端口，因此单测可以完全用替身驱动全链路。
     */
    public void process(PluginSubmit claimed) {
        Long submissionId = claimed.getId();
        PluginSubmit submission = state.load(submissionId);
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
            if (staged.hasGitRef()) {
                // Git 的 name@version 只能从克隆出的 package.json 得到：写回真实坐标后
                // 再做同版本冲突检查，再进入与 npm 完全相同的四裁决扫描链。
                state.updateGitCoordinates(submissionId, staged.packageName(), staged.version(),
                        staged.gitCommit(), staged.gitBranch(), staged.gitResolvedAt());
                submission.updateGitCoordinates(staged.packageName(), staged.version());
                submission.setSourcePayload(PluginSubmitPayload.withGitRef(
                        submission.getSourcePayload(), staged.gitBranch(), staged.gitCommit(),
                        staged.gitResolvedAt()));
                state.assertGitVersionAvailable(staged.packageName(), staged.version());
            }
            state.markScanning(submissionId, staged);
            TrustCheckReport report;
            try {
                String scanSpec = staged.hasGitRef()
                        ? com.scb.dshhub.domain.plugin.scan.PluginScanSpec.git(
                                staged.gitUrl(), staged.gitCommit())
                        : com.scb.dshhub.domain.plugin.scan.PluginScanSpec.npm(
                                staged.packageName(), staged.version());
                report = scanPort.scan(staged.tarballPath(), staged.packageName(), staged.version(), scanSpec);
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

    private void distribute(PluginSubmit submission, StagedPackage staged, TrustCheckReport report,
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
