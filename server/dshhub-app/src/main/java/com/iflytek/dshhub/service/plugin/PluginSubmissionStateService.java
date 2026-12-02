package com.iflytek.dshhub.service.plugin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.namespace.NamespaceType;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginIconStorePort;
import com.iflytek.dshhub.domain.plugin.PluginIndexState;
import com.iflytek.dshhub.domain.plugin.PluginIndexStateRepository;
import com.iflytek.dshhub.domain.plugin.PluginErrorGuidance;
import com.iflytek.dshhub.domain.plugin.PluginMarketContract;
import com.iflytek.dshhub.domain.plugin.PluginRepository;
import com.iflytek.dshhub.domain.plugin.PluginScanDecision;
import com.iflytek.dshhub.domain.plugin.PluginScanReport;
import com.iflytek.dshhub.domain.plugin.PluginScanReportRepository;
import com.iflytek.dshhub.domain.plugin.PluginScanVerdict;
import com.iflytek.dshhub.domain.plugin.PluginScanWaiverRepository;
import com.iflytek.dshhub.domain.plugin.PluginSlugRules;
import com.iflytek.dshhub.domain.plugin.PluginStatus;
import com.iflytek.dshhub.domain.plugin.PluginSubmission;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionPayload;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRepository;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionStatus;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRetryPolicy;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRouting;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import com.iflytek.dshhub.domain.plugin.PluginVersion;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVersionStatus;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.domain.plugin.ScanReportStatus;
import com.iflytek.dshhub.domain.plugin.TrustCheckReport;
import com.iflytek.dshhub.domain.review.ReviewTask;
import com.iflytek.dshhub.domain.review.ReviewTaskRepository;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;

/**
 * worker 的持久化边界：每个方法都是一个短事务，网络调用留在事务之外。
 *
 * <p>把"状态迁移 + 审计 + 索引标脏"放在同一个事务里，是为了让"提交说已上架"和
 * "索引该重建"两件事不会只落一半；跨步骤的长操作（下载、扫描、代发）刻意留在事务外，
 * 否则一次 120s 的扫描会一直占着数据库连接。
 */
public class PluginSubmissionStateService {

    private static final Logger log = LoggerFactory.getLogger(PluginSubmissionStateService.class);

    private static final int MAX_REPORT_JSON_CHARS = 1_000_000;

    private final PluginSubmissionRepository submissions;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginScanReportRepository reports;
    private final PluginScanWaiverRepository waivers;
    private final PluginIndexStateRepository indexStates;
    private final NamespaceRepository namespaces;
    private final NamespaceMemberRepository namespaceMembers;
    private final PluginIconStorePort iconStore;
    private final PluginScanDecision scanDecision;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final PluginSubmissionRetryPolicy retryPolicy;
    private final Environment environment;
    private final Clock clock;
    private final ReviewTaskRepository reviewTasks;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PluginSubmissionStateService(PluginSubmissionRepository submissions,
                                        PluginRepository plugins,
                                        PluginVersionRepository versions,
                                        PluginScanReportRepository reports,
                                        PluginScanWaiverRepository waivers,
                                        PluginIndexStateRepository indexStates,
                                        NamespaceRepository namespaces,
                                        NamespaceMemberRepository namespaceMembers,
                                        PluginIconStorePort iconStore,
                                        PluginScanDecision scanDecision,
                                        AuditLogService auditLogService,
                                        RequestIdAccessor requestIdAccessor,
                                        PluginSubmissionRetryPolicy retryPolicy,
                                        Environment environment,
                                        Clock clock,
                                        ReviewTaskRepository reviewTasks) {
        this.submissions = submissions;
        this.plugins = plugins;
        this.versions = versions;
        this.reports = reports;
        this.waivers = waivers;
        this.indexStates = indexStates;
        this.namespaces = namespaces;
        this.namespaceMembers = namespaceMembers;
        this.iconStore = iconStore;
        this.scanDecision = scanDecision;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.retryPolicy = retryPolicy;
        this.environment = environment;
        this.clock = clock;
        this.reviewTasks = reviewTasks;
    }

    @Transactional
    public List<PluginSubmission> claimBatch(String owner, int batchSize) {
        Instant now = Instant.now(clock);
        List<PluginSubmission> dispatchable = submissions.findDispatchable(now, Math.max(batchSize, 1));
        List<PluginSubmission> claimed = new ArrayList<>();
        for (PluginSubmission submission : dispatchable) {
            if (!submission.claim(now, Duration.ofMinutes(5), owner)) {
                continue;
            }
            submissions.save(submission);
            claimed.add(submission);
        }
        submissions.flush();
        return claimed;
    }

    @Transactional
    public PluginSubmission load(Long submissionId) {
        return submissions.findById(submissionId).orElse(null);
    }

    @Transactional
    public void markMaterialising(Long submissionId) {
        submissions.findById(submissionId).ifPresent(submission -> {
            submission.toMaterializing();
            submissions.save(submission);
        });
    }

    /**
     * Git 来源物化后写回真实包坐标与版本指纹。
     *
     * <p>同步受理阶段不克隆（design §4.1），因此行里先放派生占位坐标；浅克隆读到根目录
     * {@code package.json} 后写回真实 name/version，并把 commit/branch/resolved_at 冻结进快照。
     * 只有 GIT 来源、只有 MATERIALIZING 状态可以调用。
     */
    @Transactional
    public void updateGitCoordinates(Long submissionId, String packageName, String version,
                                     String gitCommit, String gitBranch, Instant gitResolvedAt) {
        submissions.findById(submissionId).ifPresent(submission -> {
            submission.updateGitCoordinates(packageName, version);
            submission.setSourcePayload(PluginSubmissionPayload.withGitRef(
                    submission.getSourcePayload(), gitBranch, gitCommit, gitResolvedAt));
            submissions.save(submission);
        });
    }

    /**
     * Git 来源的同 {@code name@version} 冲突检查（design §7.4.1 B 族）。
     *
     * <p>版本只能从克隆出的 package.json 得到，故这一条只能在异步阶段做；错误码与文案
     * 仍与同步 409 完全一致，按 {@code details.sourceType=git} 分流。
     */
    @Transactional(readOnly = true)
    public void assertGitVersionAvailable(String packageName, String version) {
        Long pluginId = plugins.findActiveByPackageName(packageName)
                .map(Plugin::getId)
                .orElse(null);
        if (pluginId == null) {
            return;
        }
        if (versions.findByPluginIdAndVersion(pluginId, version).isPresent()) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("packageName", packageName);
            detail.put("version", version);
            detail.put("sourceType", PluginSubmissionSource.GIT.dbValue());
            detail.put("existingStatus", "LISTED");
            detail.put(PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.BUMP_VERSION.code());
            throw new com.iflytek.dshhub.domain.plugin.PluginApiException(
                    "PLUGIN_CONFLICT_VERSION_EXISTS", "plugin.error.versionExists", detail);
        }
    }

    @Transactional
    public void markScanning(Long submissionId, StagedPackage staged) {
        submissions.findById(submissionId).ifPresent(submission -> {
            submission.setStagedTarballKey(staged.stagedTarballKey());
            submission.setTarballSha512(staged.sha512());
            submission.toScanning();
            submissions.save(submission);
        });
    }

    /**
     * 报告落库：成功写 {@code SUCCESS + verdict}，{@code ERROR} 写 {@code FAILED}（无 verdict）。
     * 红线也写报告——不落库就"当时为什么拦"和后续放行都没有对象可绑。
     */
    @Transactional
    public Long saveReport(Long submissionId, TrustCheckReport report,
                           PluginScanDecision.ScanJudgement judgement, String tarballSha512,
                           Integer durationMs) {
        PluginSubmission submission = requireSubmission(submissionId);
        int attemptNo = Math.max(submission.getAttemptCount(), 1);
        Optional<PluginScanReport> existing = reports.findBySubmissionIdAndAttempt(submissionId, attemptNo);
        if (existing.isPresent()) {
            return existing.get().getId();
        }
        PluginScanReport entity = buildReport(submissionId, attemptNo, report, judgement, tarballSha512, durationMs);
        PluginScanReport saved = reports.save(entity);
        submission.attachScanReport(saved.getId(), judgement.verdict());
        submissions.save(submission);
        return saved.getId();
    }

    PluginScanReport buildReport(Long submissionId, int attemptNo, TrustCheckReport report,
                                 PluginScanDecision.ScanJudgement judgement, String tarballSha512,
                                 Integer durationMs) {
        ScanReportStatus status = judgement.isError() ? ScanReportStatus.FAILED : ScanReportStatus.SUCCESS;
        String toolVersion = report.toolVersion() == null || report.toolVersion().isBlank()
                ? "unknown" : report.toolVersion();
        PluginScanReport entity = new PluginScanReport(submissionId, attemptNo, status,
                judgement.verdict(), toolVersion, Math.max(1, report.schemaVersion()));
        if (judgement.isError()) {
            entity.setErrorMessage(truncate(judgement.errorDetail(), 2000));
        }
        entity.setFingerprint(report.fingerprint());
        entity.setTarballSha512(tarballSha512);
        entity.setDurationMs(durationMs);
        entity.setCapabilities(toJson(report.capabilities() == null ? List.of() : report.capabilities()));
        entity.setRedLineCodes(toJson(report.redLineCodes() == null ? List.of() : report.redLineCodes()));
        entity.setSummary(toJson(report.summary()));
        String reportJson = toJson(reportDocument(report, judgement));
        boolean truncated = reportJson.length() > MAX_REPORT_JSON_CHARS;
        entity.setReport(truncated ? reportJson.substring(0, MAX_REPORT_JSON_CHARS) : reportJson, truncated);
        return entity;
    }

    /**
     * 未进入扫描就失败的尝试也要留一行 {@code FAILED} 报告：否则"这次尝试为什么失败"
     * 在提交视角没有落点，与"报告一律挂 submission"的口径不一致。
     */
    @Transactional
    public void saveFailureReport(Long submissionId, String errorCode, String errorDetail, int attemptCount) {
        PluginSubmission submission = submissions.findById(submissionId).orElse(null);
        if (submission == null) {
            return;
        }
        int attemptNo = Math.max(attemptCount <= 0 ? submission.getAttemptCount() : attemptCount, 1);
        if (reports.findBySubmissionIdAndAttempt(submissionId, attemptNo).isPresent()) {
            return;
        }
        PluginScanReport entity = new PluginScanReport(submissionId, attemptNo, ScanReportStatus.FAILED,
                null, "n/a", 1);
        entity.setErrorMessage(truncate(errorCode + ": " + (errorDetail == null ? "" : errorDetail), 2000));
        entity.setTarballSha512(submission.getTarballSha512());
        reports.save(entity);
    }

    @Transactional
    public boolean hasEffectiveWaiver(PluginSubmission submission, String fingerprint) {
        if (fingerprint == null || fingerprint.isBlank()) {
            return false;
        }
        return waivers.findByFingerprint(submission.getPackageName(), submission.getVersion(), fingerprint)
                .map(waiver -> waiver.isEffective())
                .orElse(false);
    }

    public static final class ScanWaiverChangedException extends RuntimeException {}

    /** 裁决通过 + 免审：npm/git 直接 {@code LISTED}；上传型来源先进 {@code PUBLISHING}。 */
    @Transactional
    public boolean markScanPassed(Long submissionId, StagedPackage staged, Long reportId,
                                  PluginScanDecision.ScanJudgement judgement, boolean waived,
                                  boolean requiresReview) {
        PluginSubmission submission = requireSubmission(submissionId);
        if (judgement.isRed()) {
            waivers.lockCoordinate(submission.getPackageName(), submission.getVersion());
            String fingerprint = reports.findById(reportId).map(PluginScanReport::getFingerprint).orElse(null);
            if (!waived || !hasEffectiveWaiver(submission, fingerprint)) {
                throw new ScanWaiverChangedException();
            }
        }
        Plugin plugin = ensurePlugin(submission, staged);
        PluginVersion version = createVersion(plugin, submission, staged, reportId, judgement, waived);
        String audit = "PLUGIN_SCAN_PASSED";
        if (waived) {
            record(submission.getSubmittedBy(), "PLUGIN_WAIVER_APPLIED", submissionId,
                    auditDetail(submission, staged, judgement, waived));
        }
        record(submission.getSubmittedBy(), audit, submissionId,
                auditDetail(submission, staged, judgement, waived));

        if (requiresReview) {
            version.markAwaitingReview();
            versions.save(version);
            if (plugin.getStatus() == PluginStatus.DRAFT) {
                plugin.markPending();
                plugins.save(plugin);
            }
            submission.toReviewPending(plugin.getId(), version.getId());
            submissions.save(submission);
            reviewTasks.save(ReviewTask.forPluginVersion(
                    version.getId(), plugin.getId(), submission.getNamespaceId(),
                    version.getVersion(), submission.getSubmittedBy()));
            record(submission.getSubmittedBy(), "PLUGIN_VERSION_AWAITING_REVIEW", submissionId,
                    auditDetail(submission, staged, judgement, waived));
            return false;
        }
        // npm 与 git 的制品本就在可分发位置（npm 冻结版本按 registry 地址分发、git 按地址+提交号），
        // 免审通过即上架——两种来源都必须走这一支，绝不能让 git 误入代发队列（design §5.2 来源分流）。
        if (PluginSubmissionSource.NPM == submission.getSource()
                || PluginSubmissionSource.GIT == submission.getSource()) {
            listVersion(plugin, version, submission, staged, judgement, waived, reportId);
            submission.toPublished(plugin.getId(), version.getId());
            submissions.save(submission);
            return true;
        }
        version.markPublishing();
        versions.save(version);
        if (plugin.getStatus() == PluginStatus.DRAFT) {
            plugin.markPending();
            plugins.save(plugin);
        }
        submission.toPublishing(plugin.getId(), version.getId());
        submissions.save(submission);
        record(submission.getSubmittedBy(), "PLUGIN_VERSION_PUBLISH_SCHEDULED", submissionId,
                auditDetail(submission, staged, judgement, waived));
        return false;
    }

    /** 上传型来源代发成功：版本与提交一起收敛为已上架。 */
    @Transactional
    public void markPublishedAfterUpload(Long submissionId, StagedPackage staged, Long reportId,
                                         PluginScanDecision.ScanJudgement judgement, boolean waived) {
        PluginSubmission submission = requireSubmission(submissionId);
        if (judgement.isRed()) {
            waivers.lockCoordinate(submission.getPackageName(), submission.getVersion());
        }
        Plugin plugin = plugins.findLockedById(submission.getPluginId())
                .orElseThrow(() -> new IllegalStateException("plugin disappeared during publication"));
        PluginVersion version = versions.findById(submission.getPluginVersionId())
                .orElseThrow(() -> new IllegalStateException("version disappeared during publication"));
        listVersion(plugin, version, submission, staged, judgement, waived, reportId);
        submission.toPublished(plugin.getId(), version.getId());
        submissions.save(submission);
    }

    /** 代发失败（不可重试/耗尽）：版本落"待上架/待审通过"，审核结论不回滚。 */
    @Transactional
    public void markPublishFailed(Long submissionId, String errorCode, String errorDetail,
                                  boolean requiresReview) {
        PluginSubmission submission = requireSubmission(submissionId);
        Long versionId = submission.getPluginVersionId();
        if (versionId != null) {
            versions.findById(versionId).ifPresent(version -> {
                if (version.getStatus() == PluginVersionStatus.PUBLISHING) {
                    version.markPublishFailedTerminal(errorCode, requiresReview);
                    versions.save(version);
                }
            });
        }
        submission.failTerminal(errorCode, errorDetail);
        submissions.save(submission);
        record(submission.getSubmittedBy(), "PLUGIN_PUBLISH_FAILED", submissionId,
                Map.of("version", submission.getVersion(), "errorCode", errorCode,
                        "retryable", false));
    }

    /**
     * 代发队列的出队查询（design §4.6 / tasks.md T13）：只读，网络调用留在事务外。
     */
    @Transactional(readOnly = true)
    public List<PluginVersion> findPublishQueuedVersions(Instant now, int limit) {
        return versions.findPublishQueued(now, Math.max(limit, 1));
    }

    /** 代发队列按版本回查提交（worker 领到版本后需要暂存包键与冻结的 name@version）。 */
    @Transactional(readOnly = true)
    public Optional<PluginSubmission> findSubmissionByVersion(Long versionId) {
        return submissions.findByPluginVersionId(versionId);
    }

    /**
     * 队列态代发成功（design §4.6 的 2xx 分支）：版本 {@code LISTED} + {@code publish_timestamp}
     * + 插件上架/指向最新版本 + 图标（若尚未入库）+ {@code markDirty}，全部在同一事务；
     * 提交随版本一起收敛（终态提交按幂等收敛语义对齐到已上架的事实）。
     */
    @Transactional
    public void markQueuedVersionListed(Long versionId, StagedPackage staged) {
        PluginSubmission submission = submissions.findByPluginVersionId(versionId).orElse(null);
        if (submission != null) {
            waivers.lockCoordinate(submission.getPackageName(), submission.getVersion());
        }
        PluginVersion version = requireVersion(versionId);
        Plugin plugin = plugins.findLockedById(version.getPluginId())
                .orElseThrow(() -> new IllegalStateException("plugin disappeared during publication"));
        requireAvailablePackage(plugin, plugin.getNamespaceId());
        long publishTimestamp = Instant.now(clock).toEpochMilli();
        version.markListed(publishTimestamp);
        versions.save(version);

        if (plugin.getStatus() == PluginStatus.DRAFT || plugin.getStatus() == PluginStatus.PENDING) {
            plugin.markListed(version.getId());
        }
        plugin.pointToLatestVersion(version.getId(), version.getScanVerdict());
        if (staged != null && staged.hasIcon() && plugin.getIconKey() == null) {
            String iconKey = iconStore.put(PluginMarketContract.pluginKey(plugin.getPackageName()),
                    staged.iconBytes(), staged.iconContentType());
            plugin.setIconKey(iconKey);
        }
        plugins.save(plugin);
        markIndexDirty();

        Long auditSubjectId = versionId;
        if (submission != null) {
            auditSubjectId = submission.getId();
            if (submission.getStatus() == PluginSubmissionStatus.REVIEW_PENDING
                    || submission.getStatus() == PluginSubmissionStatus.PUBLISHING) {
                submission.toPublished(plugin.getId(), versionId);
            } else {
                // 终态提交（PUBLISH_FAILED 手动重试成功）按幂等收敛对齐事实，不重开流程。
                submission.convergeToListed(plugin.getId(), versionId);
            }
            submissions.save(submission);
        }
        Map<String, Object> detail = Map.of(
                "version", version.getVersion(),
                "packageName", plugin.getPackageName(),
                "sourceType", version.getSubmissionSource().dbValue());
        record(version.getCreatedBy(), "PLUGIN_VERSION_LISTED", auditSubjectId, detail);
        record(version.getCreatedBy(), "PLUGIN_LISTED", auditSubjectId, detail);
    }

    /**
     * 队列态可重试失败（design §4.6 的 5xx/网络分支）：镜像计数 +1、顺延退避时间，
     * 队列态与审核结论不动；审计 {@code PLUGIN_PUBLISH_RETRY}（warning 级语义）。
     */
    @Transactional
    public void markQueuedVersionRetry(Long versionId, String sanitizedErrorCode, Instant nextAttemptAt) {
        PluginVersion version = requireVersion(versionId);
        version.schedulePublishRetry(nextAttemptAt);
        versions.save(version);
        record(version.getCreatedBy(), "PLUGIN_PUBLISH_RETRY", auditSubjectIdOf(version),
                Map.of("version", version.getVersion(),
                        "errorCode", sanitizedErrorCode,
                        "level", "warning",
                        "publishAttempt", version.getPublishAttempt()));
    }

    /**
     * 队列态停机（4xx 不可重试，或重试耗尽）：停在队列态 + 脱敏 {@code publish_error}，
     * 审核结论不回滚；审计 {@code PLUGIN_PUBLISH_FAILED}。
     */
    @Transactional
    public void markQueuedVersionFailed(Long versionId, String sanitizedErrorCode) {
        PluginVersion version = requireVersion(versionId);
        version.markPublishStopped(sanitizedErrorCode);
        versions.save(version);
        record(version.getCreatedBy(), "PLUGIN_PUBLISH_FAILED", auditSubjectIdOf(version),
                Map.of("version", version.getVersion(),
                        "errorCode", sanitizedErrorCode,
                        "retryable", false));
    }

    private Long auditSubjectIdOf(PluginVersion version) {
        return submissions.findByPluginVersionId(version.getId())
                .map(PluginSubmission::getId)
                .orElse(version.getId());
    }

    private PluginVersion requireVersion(Long versionId) {
        return versions.findById(versionId)
                .orElseThrow(() -> new IllegalStateException("plugin version not found: " + versionId));
    }

    /**
     * 红线终态：报告已落库，提交转 {@code SCAN_RED}；
     * <b>不建版本、不产生制品、不标脏索引</b>——索引不因为一条被拦下的提交而变化。
     */
    @Transactional
    public void markScanRed(Long submissionId, Long reportId, String errorCode,
                            PluginScanDecision.ScanJudgement judgement) {
        PluginSubmission submission = requireSubmission(submissionId);
        submission.toScanRed(reportId, errorCode);
        submissions.save(submission);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("version", submission.getVersion());
        detail.put("redLineCodes", judgement == null ? List.of() : judgement.outcome().name());
        detail.put("reportId", reportId);
        record(submission.getSubmittedBy(), "PLUGIN_SCAN_RED", submissionId, detail);
    }

    @Transactional
    public void failTerminal(Long submissionId, String errorCode, String errorDetail) {
        PluginSubmission submission = requireSubmission(submissionId);
        submission.failTerminal(errorCode, errorDetail);
        submissions.save(submission);
        record(submission.getSubmittedBy(), auditActionFor(errorCode), submissionId,
                Map.of("version", submission.getVersion(), "errorCode", errorCode));
    }

    @Transactional
    public void retryLater(Long submissionId, Duration delay, String errorCode) {
        PluginSubmission submission = requireSubmission(submissionId);
        submission.retryLater(Instant.now(clock), delay, errorCode);
        submissions.save(submission);
        record(submission.getSubmittedBy(), "PLUGIN_SUBMISSION_RETRY", submissionId,
                Map.of("version", submission.getVersion(), "errorCode", errorCode));
    }

    @Transactional
    public boolean isReviewRequired(Long namespaceId) {
        NamespaceType type = namespaces.findById(namespaceId)
                .map(namespace -> namespace.getType())
                .orElse(NamespaceType.TEAM);
        long memberCount = namespaceMembers.findByNamespaceId(namespaceId, PageRequest.of(0, 1))
                .getTotalElements();
        return PluginSubmissionRouting.requiresReview(type, memberCount);
    }

    public PluginSubmissionRetryPolicy retryPolicy() {
        return retryPolicy;
    }

    private void listVersion(Plugin plugin, PluginVersion version, PluginSubmission submission,
                             StagedPackage staged, PluginScanDecision.ScanJudgement judgement,
                             boolean waived, Long reportId) {
        long publishTimestamp = Instant.now(clock).toEpochMilli();
        version.markListed(publishTimestamp);
        version.attachScanReport(reportId, judgement.verdict());
        versions.save(version);
        if (plugin.getStatus() == PluginStatus.DRAFT || plugin.getStatus() == PluginStatus.PENDING) {
            plugin.markListed(version.getId());
        }
        plugin.pointToLatestVersion(version.getId(), judgement.verdict());
        if (staged != null && staged.hasIcon() && plugin.getIconKey() == null) {
            String iconKey = iconStore.put(PluginMarketContract.pluginKey(staged.packageName()),
                    staged.iconBytes(), staged.iconContentType());
            plugin.setIconKey(iconKey);
        }
        plugins.save(plugin);
        markIndexDirty();
        Map<String, Object> detail = auditDetail(submission, staged, judgement, waived);
        record(submission.getSubmittedBy(), "PLUGIN_VERSION_LISTED", submission.getId(), detail);
        record(submission.getSubmittedBy(), "PLUGIN_LISTED", submission.getId(), detail);
    }

    private Plugin ensurePlugin(PluginSubmission submission, StagedPackage staged) {
        return plugins.findLockedActiveByPackageName(staged.packageName()).map(plugin -> {
            requireAvailablePackage(plugin, submission.getNamespaceId());
            return plugin;
        }).orElseGet(() -> {
            if (plugins.existsByPackageNameAndBlockedAtIsNotNull(staged.packageName())) {
                throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_BLOCKED", "plugin.error.packageNameBlocked",
                        Map.of("packageName", staged.packageName()));
            }
            Plugin created = new Plugin(submission.getNamespaceId(),
                    PluginSlugRules.fromPackageName(staged.packageName()),
                    staged.packageName(), submission.getSubmittedBy(), visibilityOf(submission));
            return plugins.save(created);
        });
    }

    private static void requireAvailablePackage(Plugin plugin, Long namespaceId) {
        Map<String, Object> detail = Map.of("packageName", plugin.getPackageName());
        if (plugin.getBlockedAt() != null || plugin.getStatus() == PluginStatus.BLOCKED) {
            throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_BLOCKED", "plugin.error.packageNameBlocked", detail);
        }
        if (plugin.getStatus() == PluginStatus.REMOVED) {
            throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_RESERVED", "plugin.error.packageNameReserved", detail);
        }
        if (!plugin.getNamespaceId().equals(namespaceId)) {
            throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN", "plugin.error.packageNameTaken", detail);
        }
    }

    private PluginVersion createVersion(Plugin plugin, PluginSubmission submission, StagedPackage staged,
                                        Long reportId, PluginScanDecision.ScanJudgement judgement,
                                        boolean waived) {
        PluginVersion version = new PluginVersion(plugin.getId(), staged.version(), staged.sourceType(),
                submission.getSource(), submission.getSubmittedBy());
        version.setTarballKey(staged.stagedTarballKey());
        version.setTarballSizeBytes(staged.sizeBytes());
        version.setSha512(staged.sha512());
        version.setReadmeSnapshot(staged.readmeSnapshot());
        version.setMetadataSnapshot(staged.metadataSnapshot());
        version.setEnginesDsh(staged.enginesDsh());
        version.setNpmRegistry(staged.hasGitRef() ? "" : internalRegistryUrl());
        if (staged.hasGitRef()) {
            // commit + branch + resolved_at 一起落库，是同一份冻结指纹的三个部分。
            version.setGitUrl(staged.gitUrl());
            version.setGitCommit(staged.gitCommit());
            version.setGitBranch(staged.gitBranch());
            version.setGitResolvedAt(staged.gitResolvedAt());
        }
        version.attachScanReport(reportId, judgement.verdict());
        if (waived) {
            markWaived(version, judgement);
        }
        PluginVersion saved = versions.save(version);
        record(submission.getSubmittedBy(), "PLUGIN_VERSION_CREATED", submission.getId(),
                auditDetail(submission, staged, judgement, waived));
        return saved;
    }

    private void markWaived(PluginVersion version, PluginScanDecision.ScanJudgement judgement) {
        if (judgement.verdict() == PluginScanVerdict.RED) {
            version.markWaivedRed();
        }
    }

    private String internalRegistryUrl() {
        return environment.getProperty("dshhub.plugin.npm.registry-url", "");
    }

    private PluginVisibility visibilityOf(PluginSubmission submission) {
        return PluginSubmissionPayload.visibility(submission.getSourcePayload())
                .orElseThrow(() -> new IllegalStateException("submission is missing its visibility"));
    }

    private void markIndexDirty() {
        try {
            indexStates.findById((short) 1).ifPresent(state -> {
                state.markDirty(Instant.now(clock));
                indexStates.save(state);
            });
        } catch (RuntimeException e) {
            log.warn("Failed to mark the plugin index dirty: {}", e.getClass().getSimpleName());
        }
    }

    private Map<String, Object> auditDetail(PluginSubmission submission, StagedPackage staged,
                                            PluginScanDecision.ScanJudgement judgement, boolean waived) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("version", submission.getVersion());
        detail.put("packageName", submission.getPackageName());
        detail.put("sourceType", submission.getSource().dbValue());
        if (judgement != null && judgement.verdict() != null) {
            detail.put("verdict", judgement.verdict().dbValue());
        }
        detail.put("waived", waived);
        if (staged != null && staged.sha512() != null) {
            detail.put("sha512Prefix", staged.sha512().substring(0, Math.min(16, staged.sha512().length())));
        }
        return detail;
    }

    private String auditActionFor(String errorCode) {
        return switch (errorCode) {
            case PluginScanDecision.INVALID_REPORT_CODE -> "PLUGIN_SCAN_INVALID";
            case PluginScanDecision.SCAN_FAILED_CODE -> "PLUGIN_SCAN_FAILED";
            case "PLUGIN_NPM_REGISTRY_PUBLISH_FAILED" -> "PLUGIN_PUBLISH_FAILED";
            default -> "PLUGIN_SUBMISSION_INVALID";
        };
    }

    private Map<String, Object> reportDocument(TrustCheckReport report,
                                               PluginScanDecision.ScanJudgement judgement) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("schemaVersion", report.schemaVersion());
        document.put("toolVersion", report.toolVersion());
        document.put("errors", report.errors());
        document.put("capabilities", report.capabilities());
        document.put("redLines", report.redLineCodes());
        document.put("summary", report.summary());
        document.put("fingerprint", report.fingerprint());
        document.put("outcome", judgement.outcome().name());
        return document;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize scan report content", e);
        }
    }

    private void record(String actor, String action, Long submissionId, Map<String, Object> detail) {
        auditLogService.record(actor, action, "PLUGIN_SUBMISSION", submissionId,
                requestIdAccessor.current(), null, null, toJson(detail));
    }

    private PluginSubmission requireSubmission(Long submissionId) {
        return submissions.findById(submissionId)
                .orElseThrow(() -> new IllegalStateException("submission not found: " + submissionId));
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /** 供 worker 判断"是否已收敛为 LISTED"（重复投递幂等）。 */
    @Transactional
    public Optional<PluginSubmission> findListed(String packageName, String version) {
        return submissions.findListedByPackageNameAndVersion(packageName, version);
    }

    /**
     * 重复投递/唯一索引冲突的收敛落点：把本次提交指向已经上架的那条插件与版本。
     *
     * @return 是否成功收敛（找不到已上架的同事实时返回 {@code false}，由调用方继续重试）
     */
    @Transactional
    public boolean convergeToListed(Long submissionId) {
        PluginSubmission submission = requireSubmission(submissionId);
        Optional<PluginSubmission> listed = submissions.findListedByPackageNameAndVersion(
                submission.getPackageName(), submission.getVersion());
        if (listed.isEmpty() || listed.get().getPluginId() == null
                || listed.get().getPluginVersionId() == null) {
            return false;
        }
        submission.convergeToListed(listed.get().getPluginId(), listed.get().getPluginVersionId());
        submissions.save(submission);
        record(submission.getSubmittedBy(), "PLUGIN_SUBMISSION_CONVERGED", submissionId,
                Map.of("version", submission.getVersion(),
                        "pluginVersionId", listed.get().getPluginVersionId()));
        return true;
    }
}
