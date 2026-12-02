package com.iflytek.dshhub.domain.plugin;

import com.iflytek.dshhub.domain.shared.exception.DomainConflictException;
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
 * 不可变版本记录，采用 design §5.2 的七态状态机。
 *
 * <p>{@code PUBLISHING} 与发布重试只发生在上传型来源
 * （{@link PluginSubmissionSource#requiresPublication()}）；npm/git 审核通过后直接 LISTED。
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

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "git_commit", length = 40)
    private String gitCommit;

    @Column(name = "git_branch", length = 200)
    private String gitBranch;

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
    @Column(name = "metadata_snapshot", nullable = false, columnDefinition = "jsonb")
    private String metadataSnapshot = "{}";

    @Column(name = "publish_timestamp")
    private Long publishTimestamp;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PluginVersionStatus status = PluginVersionStatus.SCAN_PASSED;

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

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "created_by", nullable = false, length = 255)
    private String createdBy;

    protected PluginVersion() {
    }

    public PluginVersion(Long pluginId, String version, PluginSourceType sourceType,
                         PluginSubmissionSource submissionSource, String createdBy) {
        this.pluginId = Objects.requireNonNull(pluginId, "pluginId must not be null");
        this.version = Objects.requireNonNull(version, "version must not be null");
        setSourceType(Objects.requireNonNull(sourceType, "sourceType must not be null"));
        setSubmissionSource(Objects.requireNonNull(submissionSource, "submissionSource must not be null"));
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy must not be null");
        this.status = PluginVersionStatus.SCAN_PASSED;
        this.metadataSnapshot = "{}";
        this.publishAttempt = 0;
        this.scanWaived = false;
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

    /** 上架时间（Unix 秒）；只有 {@code LISTED} 版本才有值。索引生成要求它必须存在。 */
    public Long getPublishTimestamp() {
        return publishTimestamp;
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

    public String getGitBranch() {
        return gitBranch;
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

    public Map<String, Object> getMetadataSnapshot() {
        return MetadataJson.parse(metadataSnapshot);
    }

    public PluginVersionStatus getStatus() {
        return status;
    }

    public PluginSubmissionSource getSubmissionSource() {
        return PluginSubmissionSource.fromDbValue(submissionSource);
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

    public void setSubmissionSource(PluginSubmissionSource submissionSource) {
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

    public void setGitBranch(String gitBranch) {
        this.gitBranch = gitBranch;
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

    public void setMetadataSnapshot(Map<String, Object> metadata) {
        this.metadataSnapshot = MetadataJson.serialize(metadata == null ? Map.of() : metadata);
    }

    public void markAwaitingReview() {
        requireStatus(PluginVersionStatus.SCAN_PASSED);
        this.status = PluginVersionStatus.REVIEW_PENDING;
    }

        /**
         * 审核通过时一定写入 {@code next_attempt_at}，让
         * {@code ck_plugin_version_publish_retry_coherence} 与发布队列谓词保持一致，
         * 避免 APPROVED 行因为缺少重试时间而静默卡死。
         */
    public void markApproved(String reviewer) {
        requireNonBlank(reviewer, "reviewer");
        requireStatus(PluginVersionStatus.REVIEW_PENDING);
        this.status = PluginVersionStatus.APPROVED;
        this.nextAttemptAt = Instant.now(Clock.systemUTC());
    }

    public void markPublishing() {
        requireStatus(PluginVersionStatus.APPROVED, PluginVersionStatus.SCAN_PASSED);
        this.status = PluginVersionStatus.PUBLISHING;
    }

    public boolean hasUnwaivedRedFinding() {
        return getScanVerdict() == PluginScanVerdict.RED && !scanWaived;
    }

    public void markListed(long publishTimestamp) {
        if (hasUnwaivedRedFinding()) {
            throw new com.iflytek.dshhub.domain.shared.exception.DomainConflictException("plugin.error.scanWaiverUnavailable");
        }
        requireStatus(PluginVersionStatus.SCAN_PASSED, PluginVersionStatus.APPROVED,
                PluginVersionStatus.PUBLISHING, PluginVersionStatus.YANKED, PluginVersionStatus.REVIEW_PENDING);
        this.status = PluginVersionStatus.LISTED;
        this.publishTimestamp = publishTimestamp;
        this.publishError = null;
        this.nextAttemptAt = null;
    }

        /**
     * 可重试失败留在 PUBLISHING 并重新计算退避时间；重试耗尽则回落到 APPROVED
         * （需要审核的空间）。免审空间的调用方可再显式把它移回 SCAN_PASSED。
         */
    /**
     * 版本侧代发重试链的"可重试失败"落点（design §4.6 / §5.2）：
     * 队列态（{@code APPROVED}，或免审退回的 {@code SCAN_PASSED}）保持不变，
     * 只推进镜像计数与退避时间。
     *
     * <p>可重试失败刻意<b>不写</b> {@code publish_error}：该列是"已停机"的标记，
     * 写上它 worker 就会把这一行当作终态跳过，自动重试链会静默断掉。
     * 用户在重试期间看到的阶段文案由状态本身决定，停机后才展示脱敏原因。
     */
    public void schedulePublishRetry(Instant nextAttemptAt) {
        Objects.requireNonNull(nextAttemptAt, "nextAttemptAt must not be null");
        requireStatus(PluginVersionStatus.APPROVED, PluginVersionStatus.SCAN_PASSED);
        this.publishAttempt += 1;
        this.publishError = null;
        this.nextAttemptAt = nextAttemptAt;
    }

    /**
     * 版本侧代发重试链的停机落点（4xx 不可重试，或重试耗尽）：保留队列态与审核结论，
     * 只写脱敏原因（调用方必须传稳定错误码，不带私服地址等内部细节）。
     *
     * <p>需要审核空间的行停在 {@code APPROVED}（"已通过审核，等待发布"）；
     * 免审空间的行退回 {@code SCAN_PASSED} 且不带重试线索——失败后等手动重试，
     * 不自动重发（design §5.2 的 {@code PUBLISHING → SCAN_PASSED} 回退边）。
     */
    public void markPublishStopped(String sanitizedError) {
        requireNonBlank(sanitizedError, "sanitizedError");
        requireStatus(PluginVersionStatus.APPROVED, PluginVersionStatus.SCAN_PASSED,
                PluginVersionStatus.PUBLISHING);
        this.publishAttempt += 1;
        this.publishError = truncateError(sanitizedError);
        if (this.status == PluginVersionStatus.PUBLISHING) {
            this.status = PluginVersionStatus.SCAN_PASSED;
            this.nextAttemptAt = null;
        } else {
            // ck_plugin_version_publish_retry_coherence：APPROVED 必须携带 next_attempt_at。
            this.nextAttemptAt = Instant.now(Clock.systemUTC());
        }
    }

    /**
     * 手动重试发布（作者或管理员，design §5.2 手动重试行）：重试计数清零、清掉停机原因、
     * {@code next_attempt_at = now} 重新回到代发队列；不重走扫描与审核。
     * 队列态本身不变（免审空间的行保持 {@code SCAN_PASSED}，不制造 {@code APPROVED}）。
     */
    public void queuePublishRetry(String actor) {
        requireNonBlank(actor, "actor");
        requireStatus(PluginVersionStatus.APPROVED, PluginVersionStatus.SCAN_PASSED);
        this.publishAttempt = 0;
        this.publishError = null;
        this.nextAttemptAt = Instant.now(Clock.systemUTC());
    }

    /**
     * 代发不可重试/重试耗尽的终态落点（design §5.2）：
     * 需审核空间停在 {@code APPROVED}（"已通过、待上架"），免审空间退回 {@code SCAN_PASSED}。
     * 需审核空间保留 {@code next_attempt_at}（约束要求 APPROVED 必须携带），
     * 免审空间不带重试线索——失败后等手动重试，不自动重发。
     */
    public void markPublishFailedTerminal(String error, boolean requiresReview) {
        requireNonBlank(error, "error");
        requireStatus(PluginVersionStatus.PUBLISHING);
        this.publishAttempt += 1;
        this.publishError = truncateError(error);
        if (requiresReview) {
            this.status = PluginVersionStatus.APPROVED;
            this.nextAttemptAt = Instant.now(Clock.systemUTC());
        } else {
            this.status = PluginVersionStatus.SCAN_PASSED;
            this.nextAttemptAt = null;
        }
    }

    public void reject(String reasonCode) {
        requireNonBlank(reasonCode, "reasonCode");
        requireStatus(PluginVersionStatus.REVIEW_PENDING);
        this.status = PluginVersionStatus.REJECTED;
    }

    public void yank(String actor) {
        requireNonBlank(actor, "actor");
        requireStatus(PluginVersionStatus.LISTED);
        this.status = PluginVersionStatus.YANKED;
    }

    public void unyank(String actor) {
        requireNonBlank(actor, "actor");
        requireStatus(PluginVersionStatus.YANKED);
        this.status = PluginVersionStatus.LISTED;
    }

    public void attachScanReport(Long reportId, PluginScanVerdict verdict) {
        this.scanReportId = Objects.requireNonNull(reportId, "reportId must not be null");
        this.scanVerdict = verdict == null ? null : verdict.dbValue();
        this.scanWaived = verdict == PluginScanVerdict.RED && this.scanWaived;
    }

    /**
     * 标记"该版本的红线裁决已被有效放行"（冗余派生列，真源是 {@code plugin_scan_waiver}）。
     * 只有 red 可能为真——{@code ck_plugin_version_waived} 会拒绝其他组合。
     */
    public void clearScanWaiver() {
        scanWaived = false;
    }

    public void markWaivedRed() {
        if (getScanVerdict() != PluginScanVerdict.RED) {
            throw new IllegalStateException("only a red verdict can be waived");
        }
        this.scanWaived = true;
    }

        /** 只检查版本自身；索引生成还必须同时检查父插件状态（LISTED）。 */
    public boolean isIndexable() {
        return status == PluginVersionStatus.LISTED
                && scanVerdict != null
                && !PluginScanVerdict.fromDbValue(scanVerdict).blocksIndex();
    }

        /** 索引生成使用的完整检查：父插件 LISTED 且父 id 与本版本匹配。 */
    public boolean isIndexable(Plugin parent) {
        Objects.requireNonNull(parent, "parent must not be null");
        return parent.getStatus() == PluginStatus.LISTED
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
