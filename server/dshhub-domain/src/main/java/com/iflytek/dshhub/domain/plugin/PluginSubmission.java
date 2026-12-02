package com.iflytek.dshhub.domain.plugin;

import com.iflytek.dshhub.domain.shared.exception.DomainConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 异步提交状态机（design §5.3，DDL §6.2）。
 *
 * <p>HTTP 请求内只做毫秒级同步校验；扫描、发布与落库都在 worker 里完成。
 * npm 版本在提交时冻结进 {@code source_payload}，全链路复用这一个值，上游后续发版不影响本次提交。
 */
@Entity
@Table(name = "plugin_submission")
public class PluginSubmission {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "namespace_id", nullable = false)
    private Long namespaceId;

    @Column(name = "submitted_by", nullable = false, length = 255)
    private String submittedBy;

    @Column(nullable = false, length = 8)
    private String source;

    @Column(nullable = false, length = 24)
    private String status;

    @Column(name = "package_name", nullable = false, length = 214)
    private String packageName;

    @Column(nullable = false, length = 64)
    private String version;

    @Column(name = "plugin_id")
    private Long pluginId;

    @Column(name = "plugin_version_id")
    private Long pluginVersionId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "source_payload", nullable = false, columnDefinition = "jsonb")
    private String sourcePayload = "{}";

    @Column(name = "staged_tarball_key", length = 512)
    private String stagedTarballKey;

    @Column(name = "tarball_sha512", length = 128)
    private String tarballSha512;

    @Column(name = "scan_report_id")
    private Long scanReportId;

    @Column(length = 16)
    private String verdict;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "lease_until")
    private Instant leaseUntil;

    @Column(name = "lease_owner", length = 64)
    private String leaseOwner;

    @Column(name = "error_code", length = 64)
    private String errorCode;

    @Column(name = "error_detail", length = 2000)
    private String errorDetail;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected PluginSubmission() {
    }

    public PluginSubmission(Long namespaceId, String submittedBy, PluginSubmissionSource source,
                            String packageName, String version) {
        this.namespaceId = Objects.requireNonNull(namespaceId, "namespaceId must not be null");
        this.submittedBy = Objects.requireNonNull(submittedBy, "submittedBy must not be null");
        setSource(Objects.requireNonNull(source, "source must not be null"));
        this.packageName = Objects.requireNonNull(packageName, "packageName must not be null");
        this.version = Objects.requireNonNull(version, "version must not be null");
        this.status = PluginSubmissionStatus.RECEIVED.name();
        this.attemptCount = 0;
        this.nextAttemptAt = Instant.now(Clock.systemUTC());
        this.sourcePayload = "{}";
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

    public Long getNamespaceId() {
        return namespaceId;
    }

    public String getSubmittedBy() {
        return submittedBy;
    }

    public PluginSubmissionSource getSource() {
        return PluginSubmissionSource.fromDbValue(source);
    }

    public PluginSubmissionStatus getStatus() {
        return PluginSubmissionStatus.valueOf(status);
    }

    public String getPackageName() {
        return packageName;
    }

    public String getVersion() {
        return version;
    }

    public Long getPluginId() {
        return pluginId;
    }

    public Long getPluginVersionId() {
        return pluginVersionId;
    }

    public Map<String, Object> getSourcePayload() {
        return MetadataJson.parse(sourcePayload);
    }

    public String getStagedTarballKey() {
        return stagedTarballKey;
    }

    public String getTarballSha512() {
        return tarballSha512;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public Instant getLeaseUntil() {
        return leaseUntil;
    }

    public String getLeaseOwner() {
        return leaseOwner;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getErrorDetail() {
        return errorDetail;
    }

    public PluginScanVerdict getVerdict() {
        return verdict == null ? null : PluginScanVerdict.fromDbValue(verdict);
    }

    public Long getScanReportId() {
        return scanReportId;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setSource(PluginSubmissionSource source) {
        this.source = source.dbValue();
    }

    public void setSourcePayload(Map<String, Object> payload) {
        this.sourcePayload = MetadataJson.serialize(payload == null ? Map.of() : payload);
    }

    public void setStagedTarballKey(String stagedTarballKey) {
        this.stagedTarballKey = stagedTarballKey;
    }

    public void setTarballSha512(String tarballSha512) {
        this.tarballSha512 = tarballSha512;
    }

    /**
     * Git 来源在异步物化阶段写回真实包坐标。
     *
     * <p>同步受理阶段不克隆、不读 package.json（design §4.1），因此行里先放由规范化仓库地址
     * 派生的占位坐标；浅克隆读到根目录的 package.json 后必须写回真实 name/version，
     * 后续扫描、落版本行、索引组装才拿得到正确坐标。只允许 GIT 来源、只允许在扫描前调用。
     */
    public void updateGitCoordinates(String packageName, String version) {
        // worker 持有的内存对象仍是 RECEIVED（状态迁移发生在另一个短事务里），
        // 这里只要求"还没进入扫描"，两种状态都允许写回坐标。
        if (getStatus() != PluginSubmissionStatus.MATERIALIZING
                && getStatus() != PluginSubmissionStatus.RECEIVED) {
            throw new IllegalStateException("git coordinates can only be refreshed before scanning");
        }
        if (getSource() != PluginSubmissionSource.GIT) {
            throw new IllegalStateException("coordinates can only be refreshed for git submissions");
        }
        if (packageName == null || packageName.isBlank() || version == null || version.isBlank()) {
            throw new IllegalArgumentException("git coordinates must not be blank");
        }
        this.packageName = packageName;
        this.version = version;
    }

        /** 只有到期且当前无人持有（或租约已过期）时才允许认领。 */
    public boolean claim(Instant now, Duration lease, String owner) {
        Objects.requireNonNull(now, "now must not be null");
        Objects.requireNonNull(lease, "lease must not be null");
        requireNonBlank(owner, "owner");
        requireStatus(PluginSubmissionStatus.RECEIVED);
        if (nextAttemptAt.isAfter(now)) {
            return false;
        }
        if (leaseUntil != null && leaseUntil.isAfter(now)) {
            return false;
        }
        this.leaseUntil = now.plus(lease);
        this.leaseOwner = owner;
        this.attemptCount += 1;
        return true;
    }

    public void toMaterializing() {
        requireStatus(PluginSubmissionStatus.RECEIVED);
        this.status = PluginSubmissionStatus.MATERIALIZING.name();
    }

    /**
     * 物化完成 → 扫描中。design §5.3 的迁移不携带报告 id（报告在扫描结束后才产生），
     * 因此报告挂载走 {@link #attachScanReport(Long, PluginScanVerdict)}。
     */
    public void toScanning() {
        requireStatus(PluginSubmissionStatus.MATERIALIZING);
        this.status = PluginSubmissionStatus.SCANNING.name();
    }

    /** 报告落库后挂到提交上（红线与失败也有落点，放行与追溯才有对象可绑）。 */
    public void attachScanReport(Long reportId, PluginScanVerdict verdict) {
        this.scanReportId = Objects.requireNonNull(reportId, "reportId must not be null");
        this.verdict = verdict == null ? null : verdict.dbValue();
    }

    /** 裁决通过且空间需审核：制品只在暂存区，私服上什么都没有。 */
    public void toReviewPending(Long pluginId, Long versionId) {
        requireStatus(PluginSubmissionStatus.SCANNING);
        this.pluginId = Objects.requireNonNull(pluginId, "pluginId must not be null");
        this.pluginVersionId = Objects.requireNonNull(versionId, "versionId must not be null");
        this.status = PluginSubmissionStatus.REVIEW_PENDING.name();
    }

    /** 裁决通过且空间免审 + 上传型来源：进入代发队列。 */
    public void toPublishing(Long pluginId, Long versionId) {
        requireStatus(PluginSubmissionStatus.SCANNING);
        this.pluginId = Objects.requireNonNull(pluginId, "pluginId must not be null");
        this.pluginVersionId = Objects.requireNonNull(versionId, "versionId must not be null");
        this.status = PluginSubmissionStatus.PUBLISHING.name();
    }

    /**
     * 命中红线：报告落库、提交转 {@code SCAN_RED}，<b>不建版本、不产生制品、不标脏索引</b>。
     * 该状态刻意不在活动唯一索引内，作者改包后可立即重提。
     */
    public void toScanRed(Long reportId, String errorCode) {
        requireStatus(PluginSubmissionStatus.SCANNING);
        requireNonBlank(errorCode, "errorCode");
        this.scanReportId = Objects.requireNonNull(reportId, "reportId must not be null");
        this.verdict = PluginScanVerdict.RED.dbValue();
        this.errorCode = errorCode;
        this.status = PluginSubmissionStatus.SCAN_RED.name();
        clearLease();
    }

    public void requeueAfterWaiver(Instant now) {
        requireStatus(PluginSubmissionStatus.SCAN_RED);
        this.status = PluginSubmissionStatus.RECEIVED.name();
        this.nextAttemptAt = Objects.requireNonNull(now);
        this.finishedAt = null;
        this.errorCode = null;
        this.errorDetail = null;
    }

    public void toPublished(Long pluginId, Long versionId) {
        requireStatus(PluginSubmissionStatus.SCANNING, PluginSubmissionStatus.PUBLISHING, PluginSubmissionStatus.REVIEW_PENDING);
        this.pluginId = Objects.requireNonNull(pluginId, "pluginId must not be null");
        this.pluginVersionId = Objects.requireNonNull(versionId, "versionId must not be null");
        this.status = PluginSubmissionStatus.LISTED.name();
        this.finishedAt = Instant.now(Clock.systemUTC());
        clearLease();
    }

    /**
     * 幂等收敛：同 {@code name@version} 已经成功上架过一次（重复投递、唯一索引冲突、
     * 手动重试后发现私服上已有同版本），本次提交直接指向那个插件与版本，不再造第二条版本行。
     * {@code PUBLISH_FAILED} 也在受理之列：重试收敛时提交已终态，但版本成功了，
     * 提交必须跟上版本的事实（design §5.3 的 {@code PUBLISH_FAILED → PUBLISHING} 的收敛落点）。
     */
    public void convergeToListed(Long pluginId, Long versionId) {
        requireStatus(PluginSubmissionStatus.RECEIVED, PluginSubmissionStatus.MATERIALIZING,
                PluginSubmissionStatus.SCANNING, PluginSubmissionStatus.PUBLISHING,
                PluginSubmissionStatus.PUBLISH_FAILED);
        this.pluginId = Objects.requireNonNull(pluginId, "pluginId must not be null");
        this.pluginVersionId = Objects.requireNonNull(versionId, "versionId must not be null");
        this.status = PluginSubmissionStatus.LISTED.name();
        this.finishedAt = Instant.now(Clock.systemUTC());
        clearLease();
    }

    public void failTerminal(String code, String detail) {
        requireNonBlank(code, "code");
        this.errorCode = code;
        this.errorDetail = detail;
        this.status = terminalStatusFor(code).name();
        this.finishedAt = Instant.now(Clock.systemUTC());
        clearLease();
    }

    /** 审核拒绝（终态）：制品从未离开暂存区，因此没有可撤的包。 */
    public void toReviewRejected(String reasonCode) {
        requireNonBlank(reasonCode, "reasonCode");
        requireStatus(PluginSubmissionStatus.REVIEW_PENDING);
        this.errorCode = reasonCode;
        this.status = PluginSubmissionStatus.REVIEW_REJECTED.name();
        this.finishedAt = Instant.now(Clock.systemUTC());
        clearLease();
    }

    /** 作者撤回 / 红线超期归档：非终态才允许，释放 lease，保留报告。 */
    public void toCanceled(String reasonCode) {
        requireNonBlank(reasonCode, "reasonCode");
        if (getStatus().isTerminal()) {
            throw new DomainConflictException("PLUGIN_SUBMISSION_STATUS_CONFLICT", getStatus());
        }
        this.errorCode = reasonCode;
        this.status = PluginSubmissionStatus.CANCELED.name();
        this.finishedAt = Instant.now(Clock.systemUTC());
        clearLease();
    }

    public void retryLater(Instant now, Duration delay, String code) {
        Objects.requireNonNull(now, "now must not be null");
        Objects.requireNonNull(delay, "delay must not be null");
        this.errorCode = code;
        this.errorDetail = null;
        this.status = PluginSubmissionStatus.RECEIVED.name();
        this.nextAttemptAt = now.plus(delay);
        clearLease();
    }

    public boolean isTerminal() {
        return getStatus().isTerminal();
    }

    private void clearLease() {
        this.leaseUntil = null;
        this.leaseOwner = null;
    }

    private void requireStatus(PluginSubmissionStatus... allowed) {
        PluginSubmissionStatus current = getStatus();
        for (PluginSubmissionStatus candidate : allowed) {
            if (current == candidate) {
                return;
            }
        }
        throw new DomainConflictException("PLUGIN_SUBMISSION_STATUS_CONFLICT", current);
    }

    /**
     * 终态错误码 → 终态状态。design §5.3 的迁移表把"报告不可解析 / schemaVersion 未知"
     * 明确落到 {@code SCAN_FAILED}（而不是 {@code VALIDATION_FAILED}：后者表示"包信息与声明不一致"），
     * 因此 {@code PLUGIN_SCAN_INVALID_REPORT} 映射为 {@code SCAN_FAILED}。
     */
    private static PluginSubmissionStatus terminalStatusFor(String code) {
        return switch (code) {
            case "PLUGIN_SCAN_RED_LINE" -> PluginSubmissionStatus.SCAN_RED;
            case "PLUGIN_SCAN_FAILED", "PLUGIN_SCAN_INVALID_REPORT" -> PluginSubmissionStatus.SCAN_FAILED;
            case "PLUGIN_NPM_REGISTRY_PUBLISH_FAILED" -> PluginSubmissionStatus.PUBLISH_FAILED;
            default -> PluginSubmissionStatus.VALIDATION_FAILED;
        };
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
