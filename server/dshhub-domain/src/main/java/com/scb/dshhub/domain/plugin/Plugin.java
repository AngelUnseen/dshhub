package com.scb.dshhub.domain.plugin;

import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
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
import jakarta.persistence.Transient;
import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * 插件目录聚合（design §3.2，DDL §6.2）。
 *
 * <p>容器状态与技能侧同构：{@code status} 只区分「在用 / 已归档」，上架进度不落库——
 * {@link #isListed()} 由「存在已上架版本（{@code latestVersionId} 非空）」派生，
 * 待审/待代发则是「尚无已上架版本 + 存在在途提交」。隐藏是正交布尔，
 * 归档是唯一终态（禁止新版本与分发，包名继续占用）。
 *
 * <p>可见性刻意不在这里判定：{@link PluginVisibilityPolicy} 是唯一入口，
 * 禁止第二处按 visibility 拼逻辑。
 */
@Entity
@Table(name = "plugin")
public class Plugin {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "namespace_id", nullable = false)
    private Long namespaceId;

    @Column(nullable = false, length = 64)
    private String slug;

    @Column(name = "package_name", nullable = false, length = 214)
    private String packageName;

    @Column(name = "title_zh", length = 200)
    private String titleZh;

    @Column(name = "title_en", length = 200)
    private String titleEn;

    @Column(name = "summary_zh", columnDefinition = "TEXT")
    private String summaryZh;

    @Column(name = "summary_en", columnDefinition = "TEXT")
    private String summaryEn;

    @Column(name = "icon_key", length = 512)
    private String iconKey;

    @Column(name = "repository_url", length = 1000)
    private String repositoryUrl;

    @Column(name = "author_display", length = 120)
    private String authorDisplay;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PluginStatus status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PluginVisibility visibility;

    /** 最新已上架版本；为空即「尚无可用版本」（待审 / 待代发 / 全部撤版）。 */
    @Column(name = "latest_version_id")
    private Long latestVersionId;

    // 裁决值按小写文本存储，避免 Hibernate 写入大写值后被 ck_plugin_scan_verdict 拒绝。
    @Column(name = "latest_scan_verdict", length = 16)
    private String latestScanVerdict;

    @Column(name = "archived_at")
    private Instant archivedAt;

    @Column(name = "archived_by", length = 255)
    private String archivedBy;

    @Column(name = "archive_reason", length = 1000)
    private String archiveReason;

    @Column(name = "prompt_copy_count", nullable = false)
    private long promptCopyCount;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "created_by", nullable = false, length = 255)
    private String createdBy;

    /** 独立归属人：可转移；createdBy 永远是创建人。 */
    @Column(name = "owner_id", nullable = false, length = 255)
    private String ownerId;

    /** 与 status 正交的隐藏标志：下架 / 治理隐藏共用这一档，不参与状态迁移。 */
    @Column(name = "hidden", nullable = false)
    private boolean hidden = false;

    @Column(name = "hidden_at")
    private Instant hiddenAt;

    @Column(name = "hidden_by", length = 255)
    private String hiddenBy;

    @Column(name = "updated_by", length = 255)
    private String updatedBy;

        /** 标签实际存放在 {@code plugin_label}；聚合内只暴露 label id 集合。 */
    @Transient
    private Set<Long> labelIds = new LinkedHashSet<>();

    protected Plugin() {
    }

        /** visibility 必填：库层刻意不设 DEFAULT，漏传必须在同步校验被拒绝。 */
    public Plugin(Long namespaceId, String slug, String packageName, String createdBy,
                  PluginVisibility visibility) {
        this.namespaceId = Objects.requireNonNull(namespaceId, "namespaceId must not be null");
        this.slug = Objects.requireNonNull(slug, "slug must not be null");
        this.packageName = Objects.requireNonNull(packageName, "packageName must not be null");
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy must not be null");
        this.ownerId = createdBy;
        this.visibility = Objects.requireNonNull(visibility, "visibility must not be null");
        this.status = PluginStatus.ACTIVE;
        this.promptCopyCount = 0L;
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

    public void touch(Instant now) {
        this.updatedAt = Objects.requireNonNull(now);
    }

    public Long getId() {
        return id;
    }

    public Long getNamespaceId() {
        return namespaceId;
    }

    public String getSlug() {
        return slug;
    }

    public String getPackageName() {
        return packageName;
    }

    public String getTitleZh() {
        return titleZh;
    }

    public String getTitleEn() {
        return titleEn;
    }

    public String getSummaryZh() {
        return summaryZh;
    }

    public String getSummaryEn() {
        return summaryEn;
    }

    public String getIconKey() {
        return iconKey;
    }

    public String getRepositoryUrl() {
        return repositoryUrl;
    }

    public String getAuthorDisplay() {
        return authorDisplay;
    }

    public PluginStatus getStatus() {
        return status;
    }

    public PluginVisibility getVisibility() {
        return visibility;
    }

    public Long getLatestVersionId() {
        return latestVersionId;
    }

    public PluginScanVerdict getLatestScanVerdict() {
        return latestScanVerdict == null ? null : PluginScanVerdict.fromDbValue(latestScanVerdict);
    }

    public Instant getArchivedAt() {
        return archivedAt;
    }

    public String getArchivedBy() {
        return archivedBy;
    }

    public String getArchiveReason() {
        return archiveReason;
    }

    public long getPromptCopyCount() {
        return promptCopyCount;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public String getOwnerId() {
        return ownerId;
    }

    public boolean isHidden() {
        return hidden;
    }

    public Instant getHiddenAt() {
        return hiddenAt;
    }

    public String getHiddenBy() {
        return hiddenBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Set<Long> getLabelIds() {
        return Collections.unmodifiableSet(labelIds);
    }

    public void setTitleZh(String titleZh) {
        this.titleZh = titleZh;
    }

    public void setTitleEn(String titleEn) {
        this.titleEn = titleEn;
    }

    public void setSummaryZh(String summaryZh) {
        this.summaryZh = summaryZh;
    }

    public void setSummaryEn(String summaryEn) {
        this.summaryEn = summaryEn;
    }

    public void setIconKey(String iconKey) {
        this.iconKey = iconKey;
    }

    public void setRepositoryUrl(String repositoryUrl) {
        this.repositoryUrl = repositoryUrl;
    }

    public void setAuthorDisplay(String authorDisplay) {
        this.authorDisplay = authorDisplay;
    }

    public void setVisibility(PluginVisibility visibility) {
        this.visibility = Objects.requireNonNull(visibility, "visibility must not be null");
    }

    public void setLabelIds(Set<Long> labelIds) {
        this.labelIds = labelIds == null ? new LinkedHashSet<>() : new LinkedHashSet<>(labelIds);
    }

    /** 转移归属人：只改 ownerId，createdBy 保留创建人。 */
    public void transferOwner(String newOwnerId) {
        requireNonBlank(newOwnerId, "newOwnerId");
        this.ownerId = newOwnerId;
    }

    /**
     * 是否已上架：容器在用、未被隐藏，且存在已上架版本。
     *
     * <p>与技能侧「published = latestVersionId 非空」同构。归档只影响 {@code status}，
     * 不清 {@code latestVersionId}——归档后可取消归档，指针不需要重建。
     */
    public boolean isListed() {
        return status == PluginStatus.ACTIVE && !hidden && latestVersionId != null;
    }

    /** 是否存在已上架版本（不看隐藏与归档）：仅供「撤空版本」判断，不代表对外可见。 */
    public boolean hasListedVersion() {
        return latestVersionId != null;
    }

    /** 归档：唯一终态，禁止新版本与分发；包名继续占用。幂等。 */
    public void archive(String actor, String reason) {
        requireNonBlank(actor, "actor");
        requireNonBlank(reason, "reason");
        if (status == PluginStatus.ARCHIVED) {
            return;
        }
        this.status = PluginStatus.ARCHIVED;
        this.archivedAt = Instant.now(Clock.systemUTC());
        this.archivedBy = actor;
        this.archiveReason = reason;
    }

    /** 取消归档：回到在用，但**不自动解除隐藏**，需要再走一次显隐操作才对外可见。 */
    public void unarchive(String actor) {
        requireNonBlank(actor, "actor");
        requireStatus(PluginStatus.ARCHIVED);
        this.status = PluginStatus.ACTIVE;
        this.archivedAt = null;
        this.archivedBy = null;
        this.archiveReason = null;
    }

    /** 隐藏（下架 / 治理隐藏同一档）：只写 hidden 三列，不迁移 status。幂等。 */
    public void hide(String actor) {
        requireNonBlank(actor, "actor");
        this.hidden = true;
        this.hiddenAt = Instant.now(Clock.systemUTC());
        this.hiddenBy = actor;
    }

    public void show() {
        this.hidden = false;
        this.hiddenAt = null;
        this.hiddenBy = null;
    }

    public void attachLabel(Long labelId, String actor) {
        requireNonBlank(actor, "actor");
        this.labelIds.add(Objects.requireNonNull(labelId, "labelId must not be null"));
    }

    public void detachLabel(Long labelId, String actor) {
        requireNonBlank(actor, "actor");
        this.labelIds.remove(Objects.requireNonNull(labelId, "labelId must not be null"));
    }

    public void pointToLatestVersion(Long versionId, PluginScanVerdict verdict) {
        this.latestVersionId = Objects.requireNonNull(versionId, "versionId must not be null");
        this.latestScanVerdict = verdict == null ? null : verdict.dbValue();
    }

    public void clearLatestVersion() {
        this.latestVersionId = null;
        this.latestScanVerdict = null;
    }

    private void requireStatus(PluginStatus... allowed) {
        for (PluginStatus candidate : allowed) {
            if (this.status == candidate) {
                return;
            }
        }
        throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", this.status);
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
