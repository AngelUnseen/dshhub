package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.DomainConflictException;


import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.event.PluginReviewSubmittedEvent;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginPublicationTask;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataJson;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.scan.ScanReportStatus;
import com.scb.dshhub.domain.plugin.scan.TrustCheckReport;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRouting;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.observability.RequestIdAccessor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * worker 的持久化边界：每个方法都是一个短事务，网络调用留在事务之外。
 *
 * <p>运行时状态机、扫描轮次与代发任务都以 {@code plugin_version} 为键：这里不存在第二个
 * 状态载体，也没有「提交单」可回查。把"状态迁移 + 审计 + 索引标脏"放在同一个事务里，
 * 是为了让"版本说已上架"和"索引该重建"两件事不会只落一半；跨步骤的长操作
 * （读暂存包、扫描、代发）刻意留在事务外，否则一次 120s 的扫描会一直占着数据库连接。
 */
@Service
public class PluginVersionStateService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.scb.dshhub.repository.PluginVisibilityQueryRepository visibilityRequests;

    private static final Logger log = LoggerFactory.getLogger(PluginVersionStateService.class);

    private static final int MAX_REPORT_JSON_CHARS = 1_000_000;

    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginPublicationTaskRepository publicationTasks;
    private final PluginScanReportRepository reports;
    private final PluginScanWaiverRepository waivers;
    private final PluginIndexStateRepository indexStates;
    private final PluginIconStorePort iconStore;
    private final PluginAvatarUploadService avatarUploads;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final PluginSubmitRetryPolicy retryPolicy;
    private final Clock clock;
    private final ReviewTaskRepository reviewTasks;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PluginVersionStateService(PluginRepository plugins,
                                     PluginVersionRepository versions,
                                     PluginPublicationTaskRepository publicationTasks,
                                     PluginScanReportRepository reports,
                                     PluginScanWaiverRepository waivers,
                                     PluginIndexStateRepository indexStates,
                                     PluginIconStorePort iconStore,
                                     PluginAvatarUploadService avatarUploads,
                                     AuditLogService auditLogService,
                                     RequestIdAccessor requestIdAccessor,
                                     PluginSubmitRetryPolicy retryPolicy,
                                     Clock clock,
                                     ReviewTaskRepository reviewTasks,
                                     org.springframework.context.ApplicationEventPublisher events) {
        this.plugins = plugins;
        this.versions = versions;
        this.publicationTasks = publicationTasks;
        this.reports = reports;
        this.waivers = waivers;
        this.indexStates = indexStates;
        this.iconStore = iconStore;
        this.avatarUploads = avatarUploads;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.retryPolicy = retryPolicy;
        this.clock = clock;
        this.reviewTasks = reviewTasks;
        this.events = events;
    }

    /** Version-owned scan claim; the query uses SKIP LOCKED across worker replicas. */
    @Transactional
    public List<PluginVersion> claimVersionScanBatch(String owner, int batchSize) {
        Instant now = Instant.now(clock);
        List<PluginVersion> due = versions.findDispatchableScans(now, Math.max(batchSize, 1));
        for (PluginVersion version : due) {
            version.claimScan(now, Duration.ofMinutes(5), owner);
            versions.save(version);
        }
        versions.flush();
        return due;
    }

    /** Commit report, verdict, review/publication work and distribution pointer atomically by version. */
    @Transactional
    public void completeVersionScan(Long versionId, int expectedAttempt, StagedPackage staged,
                                    TrustCheckReport report, PluginScanDecision.ScanJudgement judgement) {
        PluginVersion version = requireScanVersion(versionId);
        assertVersionScanAttempt(version, expectedAttempt);
        if (judgement.isError()) {
            throw new IllegalArgumentException("scanner execution errors must use failVersionScan");
        }
        Plugin plugin = plugins.findLockedById(version.getPluginId())
                .orElseThrow(() -> new IllegalStateException("plugin disappeared during scan"));
        requireAvailablePackage(plugin, plugin.getNamespaceId());
        if (!plugin.getPackageName().equals(staged.packageName())
                || !version.getVersion().equals(staged.version())
                || !staged.sha512().equals(version.getSha512())) {
            throw new com.scb.dshhub.domain.shared.exception.DomainConflictException(
                    "PLUGIN_VERSION_COORDINATE_MISMATCH", versionId);
        }
        PluginScanReport scanReport = PluginScanReport.forVersion(versionId, expectedAttempt,
                ScanReportStatus.SUCCESS, judgement.verdict(),
                report.toolVersion() == null || report.toolVersion().isBlank() ? "unknown" : report.toolVersion(),
                Math.max(1, report.schemaVersion()));
        scanReport.setFingerprint(report.fingerprint());
        scanReport.setTarballSha512(staged.sha512());
        scanReport.setDurationMs((int) Math.min(report.durationMs(), Integer.MAX_VALUE));
        scanReport.setCapabilities(toJson(report.capabilities() == null ? List.of() : report.capabilities()));
        scanReport.setRedLineCodes(toJson(report.redLineCodes() == null ? List.of() : report.redLineCodes()));
        scanReport.setSummary(toJson(report.summary()));
        Map<String, Object> document = reportDocument(report, judgement);
        String reportJson = toJson(document);
        boolean truncated = reportJson.length() > MAX_REPORT_JSON_CHARS;
        if (truncated) {
            document.remove("scannerEvidence");
            reportJson = toJson(document);
        }
        scanReport.setReport(reportJson.length() <= MAX_REPORT_JSON_CHARS ? reportJson : "{}", truncated);
        Long reportId = reports.save(scanReport).getId();
        version.attachScanReport(reportId, judgement.verdict());
        version.setTarballKey(staged.stagedTarballKey());
        version.setTarballSizeBytes(staged.sizeBytes());
        version.setReadmeSnapshot(staged.readmeSnapshot());
        version.setParsedMetadataJson(snapshotWithInheritedPresentation(version, staged.parsedMetadataJson()));
        version.setEnginesDsh(staged.enginesDsh());
        boolean waived = judgement.isRed() && report.fingerprint() != null
                && waivers.findByFingerprint(plugin.getPackageName(), version.getVersion(), report.fingerprint())
                .filter(waiver -> waiver.isEffective()).isPresent();
        if (waived) {
            version.markWaivedRed();
        }
        // 与技能侧 SkillPublishService 同一条判据：可见范围决定是否送审；
        // SUPER_ADMIN 直发只是覆盖「本应送审」的那一半，不是另一套可见性规则。
        boolean reviewRequired = requiresReview(plugin) && !version.isAutoPublish();
        version.finishScan(expectedAttempt, reviewRequired);
        if (judgement.isRed() && !waived) {
            versions.save(version);
            recordVersion(version.getCreatedBy(), "PLUGIN_SCAN_RED", versionId,
                    Map.of("version", version.getVersion(), "reportId", reportId));
            return;
        }
        if (reviewRequired) {
            if (version.getStatus() == PluginVersionStatus.UPLOADED) {
                version.requestReviewAfterWaiver();
            }
            versions.save(version);
            ReviewTask task = reviewTasks.save(ReviewTask.forPluginVersion(versionId,
                    plugin.getId(), plugin.getNamespaceId(), version.getVersion(), version.getCreatedBy()));
            events.publishEvent(new PluginReviewSubmittedEvent(task.getId(), plugin.getNamespaceId(),
                    plugin.getPackageName(), version.getVersion(), Instant.now(clock)));
            recordVersion(version.getCreatedBy(), "PLUGIN_VERSION_AWAITING_REVIEW", versionId,
                    Map.of("version", version.getVersion(), "reportId", reportId));
            return;
        }
        if (!version.isAutoPublish()) {
            // 免审（PRIVATE）：与技能侧 confirm-publish 之前的状态一致——停在 UPLOADED，
            // 代发与上架都不在这里发生；只有作者显式确认后同一份制品才进入队列。
            versions.save(version);
            recordVersion(version.getCreatedBy(), "PLUGIN_VERSION_UPLOADED", versionId,
                    Map.of("version", version.getVersion(), "reportId", reportId));
            return;
        }
        releaseWithoutReview(version, plugin, versionId, reportId, staged);
    }

    /** 免审直发（{@code SUPER_ADMIN}）：与技能侧 autoPublish 同义，只跳过审核，不跳过代发。 */
    private void releaseWithoutReview(PluginVersion version, Plugin plugin, Long versionId, Long reportId,
                                      StagedPackage staged) {
        if (version.getSubmissionSource().requiresPublication()) {
            version.queueInternalPublication();
            versions.save(version);
            publicationTasks.save(new PluginPublicationTask(versionId, Instant.now(clock)));
            recordVersion(version.getCreatedBy(), "PLUGIN_VERSION_PUBLISH_SCHEDULED", versionId,
                    Map.of("version", version.getVersion(), "reportId", reportId));
            return;
        }
        version.markPublished(Instant.now(clock));
        versions.save(version);
        plugin.pointToLatestVersion(versionId);
        applyListedPresentation(plugin, version);
        // 用户选填头像优先：上架这一刻才复制进公开图标存储；包内图标只在没有头像时兜底。
        avatarUploads.activate(version, plugin);
        if (staged.hasIcon() && plugin.getActiveAvatarId() == null) {
            String avatarKey = iconStore.put(PluginMarketContract.pluginKey(plugin.getPackageName()),
                    staged.iconBytes(), staged.iconContentType());
            plugin.setActiveAvatarId(avatarKey);
        }
        plugins.save(plugin);
        markIndexDirty();
        recordVersion(version.getCreatedBy(), "PLUGIN_VERSION_LISTED", versionId,
                Map.of("version", version.getVersion(), "reportId", reportId));
    }
    @Transactional
    public void failVersionScan(Long versionId, int expectedAttempt, String errorCode,
                                String sanitizedDetail, Instant retryAt) {
        PluginVersion version = requireScanVersion(versionId);
        assertVersionScanAttempt(version, expectedAttempt);
        if (reports.findByVersionIdAndAttempt(versionId, expectedAttempt).isEmpty()) {
            PluginScanReport report = PluginScanReport.forVersion(versionId, expectedAttempt,
                    ScanReportStatus.FAILED, null, "n/a", 1);
            report.setErrorMessage(truncate(errorCode + ": " + sanitizedDetail, 2000));
            report.setTarballSha512(version.getSha512());
            reports.save(report);
        }
        if (retryAt == null) {
            version.failScan(expectedAttempt);
        } else {
            version.scheduleScanRetry(expectedAttempt, retryAt);
        }
        versions.save(version);
        recordVersion(version.getCreatedBy(), retryAt == null ? "PLUGIN_SCAN_FAILED" : "PLUGIN_SCAN_RETRY",
                versionId, Map.of("version", version.getVersion(), "errorCode", errorCode));
    }

    private static void assertVersionScanAttempt(PluginVersion version, int expectedAttempt) {
        if (version.getStatus() != PluginVersionStatus.SCANNING
                || expectedAttempt < 1 || version.getScanAttempt() != expectedAttempt) {
            throw new com.scb.dshhub.domain.shared.exception.DomainConflictException(
                    "PLUGIN_SCAN_STALE_ATTEMPT", expectedAttempt);
        }
    }

    @Transactional
    public List<PluginPublicationTask> claimPublicationTasks(String owner, int limit) {
        Instant now = Instant.now(clock);
        List<PluginPublicationTask> claimed = publicationTasks.findClaimable(now, Math.max(limit, 1));
        for (PluginPublicationTask task : claimed) {
            task.claim(owner, now, Duration.ofMinutes(5));
            publicationTasks.save(task);
        }
        return claimed;
    }

    @Transactional(readOnly = true)
    public PluginVersion loadPublicationVersion(Long versionId) {
        return requireVersion(versionId);
    }

    @Transactional(readOnly = true)
    public Plugin loadPublicationPlugin(Long pluginId) {
        return plugins.findById(pluginId)
                .orElseThrow(() -> new IllegalStateException("plugin disappeared during publication"));
    }

    @Transactional
    public void completePublicationTask(Long versionId, String owner, StagedPackage staged) {
        PluginPublicationTask task = requirePublicationTask(versionId);
        task.complete(owner, Instant.now(clock));
        markQueuedVersionListed(versionId, staged);
        publicationTasks.save(task);
    }

    @Transactional
    public void retryPublicationTask(Long versionId, String owner, String errorCode, Instant nextAttemptAt) {
        PluginPublicationTask task = requirePublicationTask(versionId);
        Instant now = Instant.now(clock);
        task.retry(owner, now, nextAttemptAt, errorCode);
        markQueuedVersionRetry(versionId, errorCode, nextAttemptAt);
        publicationTasks.save(task);
    }

    @Transactional
    public void failPublicationTask(Long versionId, String owner, String errorCode) {
        PluginPublicationTask task = requirePublicationTask(versionId);
        task.fail(owner, Instant.now(clock), errorCode);
        markQueuedVersionFailed(versionId, errorCode);
        publicationTasks.save(task);
    }

    private PluginPublicationTask requirePublicationTask(Long versionId) {
        return publicationTasks.findByVersionId(versionId)
                .orElseThrow(() -> new IllegalStateException("publication task disappeared"));
    }

    /**
     * 队列态代发成功（design §4.6 的 2xx 分支）：版本 {@code PUBLISHED} + {@code published_at}
     * + 插件上架/指向最新版本 + 图标（若尚未入库）+ {@code markDirty}，全部在同一事务。
     */
    @Transactional
    public void markQueuedVersionListed(Long versionId, StagedPackage staged) {
        PluginVersion version = requireVersion(versionId);
        Plugin plugin = plugins.findLockedById(version.getPluginId())
                .orElseThrow(() -> new IllegalStateException("plugin disappeared during publication"));
        requireAvailablePackage(plugin, plugin.getNamespaceId());
        if (visibilityRequests != null && visibilityRequests.pending(plugin.getId()).isPresent())
            throw new com.scb.dshhub.domain.shared.exception.DomainConflictException("error.skill.visibility.pending");
        version.markPublished(Instant.now(clock));
        versions.save(version);

        plugin.pointToLatestVersion(version.getId());
        applyListedPresentation(plugin, version);
        // 代发完成同样是「真正上架」：头像在这里落到公开图标存储。
        avatarUploads.activate(version, plugin);
        if (staged != null && staged.hasIcon() && plugin.getActiveAvatarId() == null) {
            String avatarKey = iconStore.put(PluginMarketContract.pluginKey(plugin.getPackageName()),
                    staged.iconBytes(), staged.iconContentType());
            plugin.setActiveAvatarId(avatarKey);
        }
        plugins.save(plugin);
        markIndexDirty();

        Map<String, Object> detail = Map.of(
                "version", version.getVersion(),
                "packageName", plugin.getPackageName(),
                "sourceType", version.getSubmissionSource().dbValue());
        recordVersion(version.getCreatedBy(), "PLUGIN_VERSION_LISTED", versionId, detail);
        recordVersion(version.getCreatedBy(), "PLUGIN_LISTED", versionId, detail);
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
        recordVersion(version.getCreatedBy(), "PLUGIN_PUBLISH_RETRY", versionId,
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
        recordVersion(version.getCreatedBy(), "PLUGIN_PUBLISH_FAILED", versionId,
                Map.of("version", version.getVersion(),
                        "errorCode", sanitizedErrorCode,
                        "retryable", false));
    }

    private PluginVersion requireVersion(Long versionId) {
        return versions.findById(versionId)
                .orElseThrow(() -> new IllegalStateException("plugin version not found: " + versionId));
    }

    private PluginVersion requireScanVersion(Long versionId) {
        return versions.findByIdForUpdate(versionId)
                .orElseThrow(() -> new IllegalStateException("plugin version not found: " + versionId));
    }

    /**
     * 把上一已上架版本的展示覆盖值继承进本次快照。
     *
     * <p>与技能侧 {@code SkillPublishService} 的版本继承分支同一规则，判定本身在
     * {@link PluginMetadata#inheritPresentationFrom}；这里只负责取来源版本与读写快照。
     * 插件没有"提交时填写展示信息"的入口，因此不需要额外判断本次是否显式传值。
     *
     * <p>继承落在扫描完成、快照首次写库的这一刻：这是 {@code parsed_metadata_json} 的唯一写入点，
     * 换到别的层会让同一份元数据被写两次。
     */
    private String snapshotWithInheritedPresentation(PluginVersion version, String parsedMetadataJson) {
        PluginMetadata parsed = PluginMetadataJson.fromJson(parsedMetadataJson);
        if (parsed == null) {
            return parsedMetadataJson;
        }
        // 发布页填写的展示信息冻结在 source_payload 里，快照落库时才合并成 override：
        // 受理阶段还没有 parsed_metadata_json，直接写会被扫描结果覆盖。
        PluginMetadata metadata = applyPortalPresentation(parsed, version.getSourcePayload());
        PluginVersion previous = versions.findPublishedByPluginIdIn(List.of(version.getPluginId())).stream()
                .filter(candidate -> !candidate.getId().equals(version.getId()))
                .findFirst()
                .orElse(null);
        PluginMetadata inherited = metadata.inheritPresentationFrom(
                PluginMetadataJson.fromJson(previous == null ? null : previous.getParsedMetadataJson()),
                previous == null ? null : previous.getVersion());
        return inherited == parsed ? parsedMetadataJson : PluginMetadataJson.toJson(inherited);
    }

    /** 把 {@code source_payload.presentation} 叠加成 override；没填过就原样返回同一个实例。 */
    private PluginMetadata applyPortalPresentation(PluginMetadata metadata, Map<String, Object> payload) {
        Map<String, String> values = PluginSubmitPayload.presentation(payload);
        if (values.isEmpty()) {
            return metadata;
        }
        PluginMetadata result = metadata;
        String displayName = values.get("displayName");
        if (displayName != null) {
            result = result.withDisplayNameOverride(displayName);
        }
        String shortDescription = values.get("shortDescription");
        String overview = values.get("overview");
        if (shortDescription != null || overview != null) {
            result = result.withPresentation(shortDescription, overview,
                    PluginMetadata.PRESENTATION_SOURCE_PORTAL);
        }
        return result;
    }

    /**
     * 上架时把快照里的展示信息写回插件行。
     *
     * <p>与技能侧 {@code SkillPublishService} 的时机一致：<b>只有真正上架的那一刻</b>才覆盖
     * {@code plugin.display_name} / {@code summary}。待审或上架失败的版本不该改动市场里已有的标题。
     */
    private void applyListedPresentation(Plugin plugin, PluginVersion version) {
        PluginMetadata metadata = PluginMetadataJson.fromJson(version.getParsedMetadataJson());
        if (metadata == null) {
            return;
        }
        plugin.setDisplayName(metadata.displayName());
        plugin.setSummary(metadata.shortDescription());
    }

    /** 与技能侧 {@code SkillPublishService} 同一条判定：可见范围决定是否送审。 */
    public boolean requiresReview(Plugin plugin) {
        return PluginSubmitRouting.requiresReview(plugin.getVisibility());
    }

    public PluginSubmitRetryPolicy retryPolicy() {
        return retryPolicy;
    }

    private static void requireAvailablePackage(Plugin plugin, Long namespaceId) {
        Map<String, Object> detail = Map.of("packageName", plugin.getPackageName());
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("plugin.error.packageNameArchived", "PLUGIN_CONFLICT_PACKAGE_NAME_ARCHIVED", detail);
        }
        if (!plugin.getNamespaceId().equals(namespaceId)) {
            throw new DomainConflictException("plugin.error.packageNameTaken", "PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN", detail);
        }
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
        if (report.evidenceJson() != null) {
            try {
                document.put("scannerEvidence", objectMapper.readTree(report.evidenceJson()));
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException("Invalid scanner evidence JSON", exception);
            }
        }
        return document;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize scan report content", e);
        }
    }

    private void recordVersion(String actor, String action, Long versionId, Map<String, Object> detail) {
        auditLogService.record(actor, action, "PLUGIN_VERSION", versionId,
                requestIdAccessor.current(), null, null, toJson(detail));
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
