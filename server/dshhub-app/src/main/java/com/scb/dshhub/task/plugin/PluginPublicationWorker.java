package com.scb.dshhub.task.plugin;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.scb.dshhub.domain.plugin.PluginPublicationTask;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.service.plugin.PluginPackageMaterializer;
import com.scb.dshhub.service.plugin.PluginVersionStateService;
import com.scb.dshhub.service.plugin.StagedPackage;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 内部代发的执行者：认领持久化任务行，把版本冻结的暂存包推到私服。
 *
 * <p>队列以 {@code plugin_publication_task}（版本 ID 唯一）为键，认领、租约、退避与停机都在
 * 短事务里完成，外部发布调用留在事务外。审核通过、免审扫描通过与手动重试都会登记任务，
 * 因此版本状态从 {@code PUBLISHING} 出发的所有路径共用这一条执行链。
 *
 * <p>幂等性由私服兜底：两个副本同时代发同一版本时，后到的会撞 {@code 409}，再按
 * "先 view 再决定" 收敛为已上架（design §4.4）。外部发布成功后若数据库更新失败，
 * 任务保持已认领，租约过期后重试并按固定包名/版本与完整性值对账，不会误报失败。
 */
@Component
@ConditionalOnProperty(prefix = "dshhub.plugin.submission", name = "worker-enabled",
        havingValue = "true", matchIfMissing = true)
public class PluginPublicationWorker {

    private static final Logger log = LoggerFactory.getLogger(PluginPublicationWorker.class);

    private final PluginVersionStateService state;
    private final PluginPackageMaterializer materializer;
    private final NpmRegistryPort npmRegistry;
    private final PluginSubmitRetryPolicy retryPolicy;
    private final int batchSize;
    private final String owner = PluginWorkerIdentity.ownerId();

    public PluginPublicationWorker(PluginVersionStateService state,
                                   PluginPackageMaterializer materializer,
                                   @Qualifier("npmRegistryHttpAdapter") NpmRegistryPort npmRegistry,
                                   PluginSubmitRetryPolicy retryPolicy,
                                   @Value("${dshhub.plugin.submission.batch-size:20}") int batchSize) {
        this.state = state;
        this.materializer = materializer;
        this.npmRegistry = npmRegistry;
        this.retryPolicy = retryPolicy;
        this.batchSize = Math.max(batchSize, 1);
    }

    @Scheduled(fixedDelayString = "${dshhub.plugin.submission.interval-ms:5000}",
            scheduler = com.scb.dshhub.config.PluginSubmitSchedulingConfig.SCHEDULER_BEAN_NAME)
    public void dispatchPublicationTasks() {
        List<PluginPublicationTask> claimed;
        try {
            claimed = state.claimPublicationTasks(owner, batchSize);
        } catch (RuntimeException e) {
            log.warn("Failed to claim plugin publication tasks: {}", e.getClass().getSimpleName());
            return;
        }
        for (PluginPublicationTask task : claimed) {
            try {
                publish(task, state.loadPublicationVersion(task.getPluginVersionId()));
            } catch (RuntimeException e) {
                // An expired lease is reclaimable. A database failure after an external publish
                // must retain the task so the next attempt can reconcile name@version.
                log.warn("Plugin publication task will be recovered: versionId={}, errorType={}",
                        task.getPluginVersionId(), e.getClass().getSimpleName());
            }
        }
    }

    void publish(PluginPublicationTask task, PluginVersion version) {
        if (!version.getSubmissionSource().requiresPublication()) {
            log.warn("Skipping a publication task for an external source: versionId={}", version.getId());
            state.failPublicationTask(version.getId(), owner, "PLUGIN_PUBLICATION_SOURCE_INVALID");
            return;
        }
        // 认领已经把本次尝试计进 attemptCount：等于上限时这一发仍要发，超出才停。
        // 不能用 `lastErrorCode != null` 当停机判据：READY 行上的末次错误只表示「上次失败已排下
        // 重试」（PluginPublicationTask#retry 会写它），终态由 status=FAILED 表示，而 FAILED 行不会被
        // 认领。按末次错误停机会让 maxAttempts 形同虚设（一次失败即终止），终态码还会落成契约外的
        // PLUGIN_PUBLICATION_RETRY_EXHAUSTED，前端只能显示「操作未完成」。
        if (task.getAttemptCount() > retryPolicy.maxAttempts()) {
            state.failPublicationTask(version.getId(), owner, "PLUGIN_PUBLICATION_RETRY_EXHAUSTED");
            return;
        }
        String packageName = state.loadPublicationPlugin(version.getPluginId()).getPackageName();
        StagedPackage staged;
        try {
            staged = materializer.materializeForPublication(version, packageName);
        } catch (LocalizedDomainException e) {
            // 暂存包被清理/内容不一致等：不可自动修复，停机等人工介入。
            state.failPublicationTask(version.getId(), owner, e.errorCode());
            return;
        } catch (RuntimeException e) {
            retryOrFail(task, "PLUGIN_NPM_REGISTRY_UNREACHABLE");
            return;
        }
        boolean published = false;
        try {
            npmRegistry.publish(staged.tarballPath(), staged.packageName(), staged.version());
            published = true;
        } catch (LocalizedDomainException e) {
            handlePublishError(task, version, packageName, e);
        } catch (RuntimeException e) {
            retryOrFail(task, "PLUGIN_NPM_REGISTRY_UNREACHABLE");
        } finally {
            Path workDir = staged.tarballPath() == null ? null : staged.tarballPath().getParent();
            if (workDir != null) {
                materializer.cleanup(workDir);
            }
        }
        if (published) {
            state.completePublicationTask(version.getId(), owner, staged);
        }
    }

    private void handlePublishError(PluginPublicationTask task, PluginVersion version,
                                    String packageName, LocalizedDomainException e) {
        if ("PLUGIN_CONFLICT_VERSION_EXISTS".equals(e.errorCode())) {
            // Q1 幂等收敛（design §4.4）：私服对同 name@version 重复发布返回 409 时，
            // 只有 registry 的完整性值与审批记录绑定的摘要一致，才收敛为已上架。
            com.scb.dshhub.domain.plugin.source.NpmPackageMetadata metadata;
            try {
                metadata = npmRegistry.resolveMetadata(packageName, version.getVersion());
            } catch (RuntimeException viewFailure) {
                retryOrFail(task, "PLUGIN_NPM_REGISTRY_UNREACHABLE");
                return;
            }
            String digest = version.getSha512();
            if (digest == null || !digest.matches("[0-9a-fA-F]{128}")) {
                state.failPublicationTask(version.getId(), owner, e.errorCode());
                return;
            }
            String integrity = "sha512-" + java.util.Base64.getEncoder()
                    .encodeToString(java.util.HexFormat.of().parseHex(digest));
            if (!integrity.equals(metadata.shasum())) {
                state.failPublicationTask(version.getId(), owner, e.errorCode());
                return;
            }
            state.completePublicationTask(version.getId(), owner, null);
            return;
        }
        if (isRetryable(e)) {
            retryOrFail(task, e.errorCode());
            return;
        }
        state.failPublicationTask(version.getId(), owner, e.errorCode());
    }

    /**
     * 可重试失败的统一落点：还没到 {@code maxAttempts} 就排下一次（2^n 退避、cap 5m）；
     * 已到就停机 + 告警。审核结论在任何分支都不回滚。
     */
    private void retryOrFail(PluginPublicationTask task, String sanitizedErrorCode) {
        int attemptCount = task.getAttemptCount();
        if (retryPolicy.exhausted(attemptCount)) {
            state.failPublicationTask(task.getPluginVersionId(), owner, sanitizedErrorCode);
            log.warn("Plugin publish retries exhausted; version stays unlisted until a manual retry: "
                    + "versionId={}, attempt={}", task.getPluginVersionId(), attemptCount);
            return;
        }
        Instant nextAttemptAt = Instant.now().plus(retryPolicy.backoff(attemptCount));
        state.retryPublicationTask(task.getPluginVersionId(), owner, sanitizedErrorCode, nextAttemptAt);
    }

    /** 私服不可达（含网络抖动）是唯一可自动重试的家族；凭据/包体问题重发也不会变好。 */
    private static boolean isRetryable(LocalizedDomainException e) {
        if (Boolean.TRUE.equals(e.details().get("retryable"))) {
            return true;
        }
        return "PLUGIN_NPM_REGISTRY_UNREACHABLE".equals(e.errorCode());
    }
}
