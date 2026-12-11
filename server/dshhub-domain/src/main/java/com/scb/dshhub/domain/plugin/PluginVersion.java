package com.scb.dshhub.domain.plugin;

import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 插件版本记录。新受理链路以版本为运行时目标；旧提交链路尚未切换。
 *
 * <p>{@code PUBLISHING} 与发布重试只发生在上传型来源
 * （{@link PluginSubmitSource#requiresPublication()}）；npm/git 审核通过后直接 PUBLISHED。
 */
@Entity
@Table(name = "plugin_version")
public class PluginVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "plugin_id", nullable = false)
    private Long pluginId;

    @Column(nullable = false, length = 64)
    private String version;

        // 直接存小写来源文本，满足 ck_plugin_version_source 的取值约束。
    @Column(name = "source_type", nullable = false, length = 8)
    private String sourceType;

    @Column(name = "npm_registry", length = 500)
    private String npmRegistry;

    @Column(name = "git_url", length = 1000)
    private String gitUrl;

    @Column(name = "git_commit", length = 40)
    private String gitCommit;

    @Column(name = "git_resolved_at")
    private Instant gitResolvedAt;

    @Column(name = "engines_dsh", length = 200)
    private String enginesDsh;

    @Column(name = "tarball_key", length = 512)
    private String tarballKey;

    @Column(name = "tarball_size_bytes")
    private Long tarballSizeBytes;

    @Column(length = 128)
    private String sha512;

    @Column(name = "readme_snapshot", columnDefinition = "TEXT")
    private String readmeSnapshot;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "parsed_metadata_json", columnDefinition = "jsonb")
    private String parsedMetadataJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "source_payload", nullable = false, columnDefinition = "jsonb")
    private String sourcePayload = "{}";

    /** 成员文件数；与 {@code skill_version.file_count} 同义。 */
    @Column(name = "file_count", nullable = false)
    private int fileCount;

    /** 成员文件未压缩总字节；与 {@code skill_version.total_size} 同义。 */
    @Column(name = "total_size", nullable = false)
    private long totalSize;

    /**
     * 本次发布引用的插件头像私有对象键（{@code plugin-avatars/uploads/{uuid}.png}）。
     *
     * <p>与技能侧「头像候选绑定版本」同义：受理时由 {@code plugin_avatar_upload.plugin_version_id}
     * 消费，上架时复制进 {@code dsh/icons/{pluginKey}.png} 并写入 {@code plugin.active_avatar_id}。
     * 未选填为 {@code null}；包内图标只在没有生效头像时兜底。
     */
    @Column(name = "avatar_object_key", length = 512)
    private String avatarObjectKey;

    @Column(name = "scan_attempt", nullable = false)
    private int scanAttempt;

    @Column(name = "scan_lease_owner", length = 64)
    private String scanLeaseOwner;

    @Column(name = "scan_lease_until")
    private Instant scanLeaseUntil;

    @Column(name = "scan_next_attempt_at")
    private Instant scanNextAttemptAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PluginVersionStatus status = PluginVersionStatus.DRAFT;

    /** 版本说明：与 {@code skill_version.changelog} 同型。发布链路不写，只有重新发布继承源版本。 */
    @Column(columnDefinition = "TEXT")
    private String changelog;

    /** 与 {@code skill_version.requested_visibility} 同义：提审时请求的目标可见范围。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "requested_visibility", length = 20)
    private PluginVisibility requestedVisibility;

    /** 与 {@code SkillPublishService} 的 autoPublish 同义：受理时命中 SUPER_ADMIN 直发。 */
    @Column(name = "auto_publish", nullable = false)
    private boolean autoPublish;

    @Column(name = "submission_source", nullable = false, length = 8)
    private String submissionSource;

    @Column(name = "scan_verdict", length = 16)
    private String scanVerdict;

    @Column(name = "scan_report_id")
    private Long scanReportId;

    @Column(name = "scan_waived", nullable = false)
    private boolean scanWaived;

    @Column(name = "publish_attempt", nullable = false)
    private int publishAttempt;

    @Column(name = "publish_error", length = 1000)
    private String publishError;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "created_by", nullable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_by")
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;


    protected PluginVersion() {
    }

    public PluginVersion(Long pluginId, String version, PluginSourceType sourceType,
                         PluginSubmitSource submissionSource, String createdBy) {
        this.pluginId = Objects.requireNonNull(pluginId, "pluginId must not be null");
        this.version = Objects.requireNonNull(version, "version must not be null");
        setSourceType(Objects.requireNonNull(sourceType, "sourceType must not be null"));
        setSubmissionSource(Objects.requireNonNull(submissionSource, "submissionSource must not be null"));
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy must not be null");
        this.status = PluginVersionStatus.DRAFT;
        this.publishAttempt = 0;
        this.scanWaived = false;
    }

    public static PluginVersion newSubmission(Long pluginId, String version, PluginSourceType sourceType,
                                               PluginSubmitSource submissionSource, String createdBy) {
        PluginVersion result = new PluginVersion(pluginId, version, sourceType, submissionSource, createdBy);
        result.status = PluginVersionStatus.DRAFT;
        return result;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now(Clock.systemUTC());
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now(Clock.systemUTC());
    }

    public Long getId() {
        return id;
    }

    public Long getPluginId() {
        return pluginId;
    }

    public String getVersion() {
        return version;
    }

    /** 版本说明；未填写为 {@code null}（与技能侧 {@code SkillVersion#getChangelog()} 同义）。 */
    public String getChangelog() {
        return changelog;
    }

    /** 提审时请求的目标可见范围；未指定为 {@code null}（与技能侧 {@code SkillVersion#getRequestedVisibility()} 同义）。 */
    public PluginVisibility getRequestedVisibility() {
        return requestedVisibility;
    }

    public void setRequestedVisibility(PluginVisibility requestedVisibility) {
        this.requestedVisibility = requestedVisibility;
    }

    /** 受理时命中 {@code SUPER_ADMIN} 直发；扫描通过后跳过人工审核。 */
    public boolean isAutoPublish() {
        return autoPublish;
    }

    public void setAutoPublish(boolean autoPublish) {
        this.autoPublish = autoPublish;
    }

    /** 上架时间（绝对时刻）；只有 {@code PUBLISHED} 版本才有值。索引生成要求它必须存在。 */
    public Instant getPublishedAt() {
        return publishedAt;
    }

    public PluginSourceType getSourceType() {
        return PluginSourceType.fromDbValue(sourceType);
    }

    public String getNpmRegistry() {
        return npmRegistry;
    }

    public String getGitUrl() {
        return gitUrl;
    }

    public String getGitCommit() {
        return gitCommit;
    }

    public Instant getGitResolvedAt() {
        return gitResolvedAt;
    }

    public String getEnginesDsh() {
        return enginesDsh;
    }

    public String getTarballKey() {
        return tarballKey;
    }

    public Long getTarballSizeBytes() {
        return tarballSizeBytes;
    }

    public String getSha512() {
        return sha512;
    }

    public String getReadmeSnapshot() {
        return readmeSnapshot;
    }

    /**
     * 版本级元数据快照原文（JSON）。
     *
     * <p>与技能侧 {@code SkillVersion#getParsedMetadataJson} 同名同角色：投影需要把快照原样带出去时用它。
     * 需要按键取值时由调用方自行解析（例如 {@code MetadataJson#parse}），实体不提供类型化副本。
     *
     * <p>物化之前为 {@code null}（草稿 / 尚未扫描完成），调用方必须判空再解析。
     */
    public String getParsedMetadataJson() {
        return parsedMetadataJson;
    }

    public Map<String, Object> getSourcePayload() {
        return MetadataJson.parse(sourcePayload);
    }

    /** 成员文件数；未写入制品时为 0。 */
    public int getFileCount() {
        return fileCount;
    }

    /** 成员文件未压缩总字节；未写入制品时为 0。 */
    public long getTotalSize() {
        return totalSize;
    }

    /** 本次发布引用的插件头像私有对象键；未选填为 {@code null}。 */
    public String getAvatarObjectKey() {
        return avatarObjectKey;
    }

    /** 受理时绑定已暂存头像：这里只记对象键，生效时机是版本真正上架。 */
    public void setAvatarObjectKey(String avatarObjectKey) {
        this.avatarObjectKey = avatarObjectKey;
    }

    public int getScanAttempt() {
        return scanAttempt;
    }

    public String getScanLeaseOwner() {
        return scanLeaseOwner;
    }

    public Instant getScanLeaseUntil() {
        return scanLeaseUntil;
    }

    public Instant getScanNextAttemptAt() {
        return scanNextAttemptAt;
    }

    public PluginVersionStatus getStatus() {
        return status;
    }

    public PluginSubmitSource getSubmissionSource() {
        return PluginSubmitSource.fromDbValue(submissionSource);
    }

    public PluginScanVerdict getScanVerdict() {
        return scanVerdict == null ? null : PluginScanVerdict.fromDbValue(scanVerdict);
    }

    public Long getScanReportId() {
        return scanReportId;
    }

    public boolean isScanWaived() {
        return scanWaived;
    }

    public int getPublishAttempt() {
        return publishAttempt;
    }

    public String getPublishError() {
        return publishError;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public void setSourceType(PluginSourceType sourceType) {
        this.sourceType = sourceType.dbValue();
    }

    /** 原样落库，不做去空白：说明文本的换行与缩进属于内容本身。 */
    public void setChangelog(String changelog) {
        this.changelog = changelog;
    }

    public void setSubmissionSource(PluginSubmitSource submissionSource) {
        this.submissionSource = submissionSource.dbValue();
    }

    public void setNpmRegistry(String npmRegistry) {
        this.npmRegistry = npmRegistry;
    }

    public void setGitUrl(String gitUrl) {
        this.gitUrl = gitUrl;
    }

    public void setGitCommit(String gitCommit) {
        this.gitCommit = gitCommit;
    }

    public void setGitResolvedAt(Instant gitResolvedAt) {
        this.gitResolvedAt = gitResolvedAt;
    }

    public void setEnginesDsh(String enginesDsh) {
        this.enginesDsh = enginesDsh;
    }

    public void setTarballKey(String tarballKey) {
        this.tarballKey = tarballKey;
    }

    public void setTarballSizeBytes(Long tarballSizeBytes) {
        this.tarballSizeBytes = tarballSizeBytes;
    }

    public void setSha512(String sha512) {
        this.sha512 = sha512;
    }

    public void setReadmeSnapshot(String readmeSnapshot) {
        this.readmeSnapshot = readmeSnapshot;
    }

    /** 原样落库，不做 {@code "{}"} 兜底：空快照与"尚未物化"是两件事，不能互相冒充。 */
    public void setParsedMetadataJson(String parsedMetadataJson) {
        this.parsedMetadataJson = parsedMetadataJson;
    }

    public void setSourcePayload(Map<String, Object> payload) {
        this.sourcePayload = MetadataJson.serialize(payload == null ? Map.of() : payload);
    }

    /**
     * 登记本版本的制品：整包键、体积、指纹与文件统计一次写入。
     *
     * <p>与技能侧 {@code SkillPublishService} 写完对象后回写 {@code fileCount/totalSize/bundleReady}
     * 同义：对象先落盘，行上只记结果，避免出现“行说有、对象没有”的中间态。
     */
    public void recordArtifact(String tarballKey, long tarballSizeBytes, String sha512,
                               int fileCount, long totalSize) {
        this.tarballKey = tarballKey;
        this.tarballSizeBytes = tarballSizeBytes;
        this.sha512 = sha512;
        this.fileCount = fileCount;
        this.totalSize = totalSize;
    }

    /** New submissions start with a durable version before scanning is dispatched. */
    public int beginScan() {
        requireStatus(PluginVersionStatus.DRAFT, PluginVersionStatus.SCAN_FAILED,
                PluginVersionStatus.UPLOADED);
        this.scanAttempt += 1;
        this.status = PluginVersionStatus.SCANNING;
        this.scanNextAttemptAt = null;
        return scanAttempt;
    }

    /** Claim one due scan under a database row lock; an expired lease starts a new attempt. */
    public int claimScan(Instant now, java.time.Duration lease, String owner) {
        Objects.requireNonNull(now, "now must not be null");
        Objects.requireNonNull(lease, "lease must not be null");
        requireNonBlank(owner, "owner");
        if (status == PluginVersionStatus.SCANNING) {
            if (scanLeaseUntil == null || scanLeaseUntil.isAfter(now)) {
                throw new DomainConflictException("PLUGIN_SCAN_LEASE_ACTIVE", id);
            }
        } else {
            requireStatus(PluginVersionStatus.DRAFT, PluginVersionStatus.SCAN_FAILED);
            if (scanNextAttemptAt != null && scanNextAttemptAt.isAfter(now)) {
                throw new DomainConflictException("PLUGIN_SCAN_NOT_DUE", id);
            }
        }
        scanAttempt += 1;
        status = PluginVersionStatus.SCANNING;
        scanNextAttemptAt = null;
        scanLeaseOwner = owner;
        scanLeaseUntil = now.plus(lease);
        return scanAttempt;
    }

    public void scheduleScanRetry(int expectedAttempt, Instant due) {
        Objects.requireNonNull(due, "due must not be null");
        failScan(expectedAttempt);
        scanNextAttemptAt = due;
    }

    /** A scanner execution failure is distinct from a completed red-line judgement. */
    public void failScan(int expectedAttempt) {
        requireStatus(PluginVersionStatus.SCANNING);
        requireScanAttempt(expectedAttempt);
        this.status = PluginVersionStatus.SCAN_FAILED;
        this.scanLeaseOwner = null;
        this.scanLeaseUntil = null;
    }

    /** Completed scanning leaves the artifact staged when review or a waiver blocks release. */
    public void finishScan(int expectedAttempt, boolean needsReview) {
        requireStatus(PluginVersionStatus.SCANNING);
        requireScanAttempt(expectedAttempt);
        if (scanVerdict == null || scanReportId == null) {
            throw new IllegalStateException("a completed scan requires an attached report and verdict");
        }
        this.status = getScanVerdict() == PluginScanVerdict.RED || !needsReview
                ? PluginVersionStatus.UPLOADED : PluginVersionStatus.PENDING_REVIEW;
        this.scanLeaseOwner = null;
        this.scanLeaseUntil = null;
    }

    public void requestReviewAfterWaiver() {
        requireStatus(PluginVersionStatus.UPLOADED);
        if (getScanVerdict() != PluginScanVerdict.RED || !scanWaived) {
            throw new DomainConflictException("PLUGIN_SCAN_RED_NOT_WAIVED", id);
        }
        this.status = PluginVersionStatus.PENDING_REVIEW;
    }

    private void requireScanAttempt(int expectedAttempt) {
        if (expectedAttempt < 1 || scanAttempt != expectedAttempt) {
            throw new DomainConflictException("PLUGIN_SCAN_STALE_ATTEMPT", expectedAttempt);
        }
    }

    /** Review approval and review-free uploads both enter the same internal publication queue. */
    public void queueInternalPublication() {
        requireStatus(PluginVersionStatus.PENDING_REVIEW, PluginVersionStatus.UPLOADED,
                PluginVersionStatus.PUBLISH_FAILED);
        requireReleaseAllowed();
        this.status = PluginVersionStatus.PUBLISHING;
        this.publishError = null;
        this.nextAttemptAt = Instant.now(Clock.systemUTC());
    }

    public void failPublication(String sanitizedError) {
        requireNonBlank(sanitizedError, "sanitizedError");
        requireStatus(PluginVersionStatus.PUBLISHING);
        this.status = PluginVersionStatus.PUBLISH_FAILED;
        this.publishError = truncateError(sanitizedError);
        this.nextAttemptAt = null;
    }

    public void markAwaitingReview() {
        requireStatus(PluginVersionStatus.UPLOADED);
        requireReleaseAllowed();
        this.status = PluginVersionStatus.PENDING_REVIEW;
    }

    public void markPublished(Instant publishedAt) {
        requireStatus(PluginVersionStatus.PUBLISHING, PluginVersionStatus.PENDING_REVIEW,
                PluginVersionStatus.UPLOADED);
        requireReleaseAllowed();
        this.status = PluginVersionStatus.PUBLISHED;
        this.publishedAt = Objects.requireNonNull(publishedAt, "publishedAt must not be null");
        this.publishError = null;
        this.nextAttemptAt = null;
    }

    /** 可重试的代发失败保留 PUBLISHING，并安排下一次尝试。 */
    public void schedulePublishRetry(Instant nextAttemptAt) {
        Objects.requireNonNull(nextAttemptAt, "nextAttemptAt must not be null");
        requireStatus(PluginVersionStatus.PUBLISHING);
        this.publishAttempt += 1;
        this.publishError = null;
        this.nextAttemptAt = nextAttemptAt;
    }

    /** 代发停机后进入 PUBLISH_FAILED，保留脱敏原因供手动重试。 */
    public void markPublishStopped(String sanitizedError) {
        requireNonBlank(sanitizedError, "sanitizedError");
        requireStatus(PluginVersionStatus.PUBLISHING);
        this.publishAttempt += 1;
        this.publishError = truncateError(sanitizedError);
        this.status = PluginVersionStatus.PUBLISH_FAILED;
        this.nextAttemptAt = null;
    }

    /** 手动重试清除失败信息，并从 PUBLISH_FAILED 回到 PUBLISHING。 */
    public void queuePublishRetry(String actor) {
        requireNonBlank(actor, "actor");
        requireStatus(PluginVersionStatus.PUBLISH_FAILED);
        this.publishAttempt = 0;
        this.publishError = null;
        this.nextAttemptAt = Instant.now(Clock.systemUTC());
        this.status = PluginVersionStatus.PUBLISHING;
    }

    public void reject(String reasonCode) {
        requireNonBlank(reasonCode, "reasonCode");
        requireStatus(PluginVersionStatus.PENDING_REVIEW);
        this.status = PluginVersionStatus.REJECTED;
    }

    /** 撤回审核：{@code PENDING_REVIEW -> UPLOADED}。 */
    public void withdrawReview() {
        requireStatus(PluginVersionStatus.PENDING_REVIEW);
        this.status = PluginVersionStatus.UPLOADED;
    }

    public void yank(String actor) {
        requireNonBlank(actor, "actor");
        requireStatus(PluginVersionStatus.PUBLISHED);
        this.status = PluginVersionStatus.YANKED;
    }

    public void attachScanReport(Long reportId, PluginScanVerdict verdict) {
        this.scanReportId = Objects.requireNonNull(reportId, "reportId must not be null");
        this.scanVerdict = verdict == null ? null : verdict.dbValue();
        // A waiver belongs to a report fingerprint. A new report must prove it again.
        this.scanWaived = false;
    }

    /** Breaks the report reference before a whole-plugin delete removes submissions and their reports. */
    public void detachScanReport() {
        this.scanReportId = null;
    }

    /**
     * 标记"该版本的红线裁决已被有效放行"（冗余派生列，真源是 {@code plugin_scan_waiver}）。
     * 只有 red 可能为真——{@code ck_plugin_version_waived} 会拒绝其他组合。
     */
    public void markWaivedRed() {
        if (getScanVerdict() != PluginScanVerdict.RED) {
            throw new IllegalStateException("only a red verdict can be waived");
        }
        this.scanWaived = true;
    }

    /** 只检查版本自身；索引生成还必须同时检查父插件是否对外发布。 */
    public boolean isIndexable() {
        return status == PluginVersionStatus.PUBLISHED
                && scanVerdict != null
                && (!PluginScanVerdict.fromDbValue(scanVerdict).blocksIndex() || scanWaived);
    }

    /** 索引生成使用的完整检查：父插件对外发布且父 id 与本版本匹配。 */
    public boolean isIndexable(Plugin parent) {
        Objects.requireNonNull(parent, "parent must not be null");
        return parent.isPublished()
                && Objects.equals(parent.getId(), pluginId)
                && isIndexable();
    }

    private void requireStatus(PluginVersionStatus... allowed) {
        for (PluginVersionStatus candidate : allowed) {
            if (this.status == candidate) {
                return;
            }
        }
        throw new DomainConflictException("PLUGIN_VERSION_STATUS_CONFLICT", this.status);
    }

    private void requireReleaseAllowed() {
        if (getScanVerdict() == PluginScanVerdict.RED && !scanWaived) {
            throw new DomainConflictException("PLUGIN_SCAN_RED_NOT_WAIVED", id);
        }
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    /** {@code publish_error} 列上限 1000 字符；超长截断，绝不因原因过长让整个事务失败。 */
    private static String truncateError(String error) {
        return error.length() <= 1000 ? error : error.substring(0, 1000);
    }
}
