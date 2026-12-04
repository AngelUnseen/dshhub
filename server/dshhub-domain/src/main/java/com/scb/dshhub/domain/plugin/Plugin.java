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
 * <p>状态机属于插件自身，绝不复用技能状态。可见性刻意不在这里判定：
 * {@link PluginVisibilityPolicy} 是唯一入口，禁止第二处按 visibility 拼逻辑。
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
    private PluginStatus status = PluginStatus.DRAFT;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PluginVisibility visibility;

    @Column(name = "latest_version_id")
    private Long latestVersionId;

    // 裁决值按小写文本存储，避免 Hibernate 写入大写值后被 ck_plugin_scan_verdict 拒绝。
    @Column(name = "latest_scan_verdict", length = 16)
    private String latestScanVerdict;

    @Column(name = "blocked_at")
    private Instant blockedAt;

    @Column(name = "blocked_by", length = 255)
    private String blockedBy;

    @Column(name = "block_reason", length = 1000)
    private String blockReason;

    @Column(name = "removed_at")
    private Instant removedAt;

    @Column(name = "removed_by", length = 255)
    private String removedBy;

    @Column(name = "remove_reason", length = 1000)
    private String removeReason;

    @Column(name = "name_released_at")
    private Instant nameReleasedAt;

    @Column(name = "name_released_by", length = 255)
    private String nameReleasedBy;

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

    /** 与 status 正交的隐藏治理标志；true 时 status 保持原值。 */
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
        this.status = PluginStatus.DRAFT;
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

    public Instant getBlockedAt() {
        return blockedAt;
    }

    public Instant getRemovedAt() {
        return removedAt;
    }

    public Instant getNameReleasedAt() {
        return nameReleasedAt;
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

    public void setHidden(boolean hidden) {
        this.hidden = hidden;
    }

    public void setHiddenAt(Instant hiddenAt) {
        this.hiddenAt = hiddenAt;
    }

    public void setHiddenBy(String hiddenBy) {
        this.hiddenBy = hiddenBy;
    }

    /** 转移归属人：只改 ownerId，createdBy 保留创建人。 */
    public void transferOwner(String newOwnerId) {
        requireNonBlank(newOwnerId, "newOwnerId");
        this.ownerId = newOwnerId;
    }

    public void markPending() {
        requireStatus(PluginStatus.DRAFT);
        this.status = PluginStatus.PENDING;
    }

    public void markListed(Long versionId) {
        requireStatus(PluginStatus.DRAFT, PluginStatus.PENDING, PluginStatus.HIDDEN);
        this.status = PluginStatus.LISTED;
        this.latestVersionId = Objects.requireNonNull(versionId, "versionId must not be null");
    }

        /** 下架理由只写审计；plugin 表没有 hidden-reason 列。 */
    public void hide(String actor, String reasonCode) {
        requireNonBlank(actor, "actor");
        requireNonBlank(reasonCode, "reasonCode");
        requireStatus(PluginStatus.LISTED, PluginStatus.PENDING);
        this.status = PluginStatus.HIDDEN;
    }

    public void restore(String actor) {
        requireNonBlank(actor, "actor");
        requireStatus(PluginStatus.HIDDEN);
        this.status = PluginStatus.LISTED;
    }

    public void block(String actor, String reason) {
        requireNonBlank(actor, "actor");
        requireNonBlank(reason, "reason");
        requireStatus(PluginStatus.DRAFT, PluginStatus.PENDING, PluginStatus.LISTED, PluginStatus.HIDDEN);
        this.status = PluginStatus.BLOCKED;
        this.blockedAt = Instant.now(Clock.systemUTC());
        this.blockedBy = actor;
        this.blockReason = reason;
    }

    public void unblock(String actor, String reason) {
        requireNonBlank(actor, "actor");
        requireNonBlank(reason, "reason");
        requireStatus(PluginStatus.BLOCKED, PluginStatus.REMOVED);
        if (blockedAt == null) {
            throw new DomainConflictException("PLUGIN_STATUS_CONFLICT", this.status);
        }
        this.blockedAt = null;
        this.blockedBy = null;
        this.blockReason = null;
                // 刻意落到 HIDDEN：解除黑名单不自动恢复对外上架。
        if (this.status == PluginStatus.BLOCKED) {
            this.status = PluginStatus.HIDDEN;
        }
    }

    public void remove(String actor, String reason) {
        requireNonBlank(actor, "actor");
        requireNonBlank(reason, "reason");
        requireStatus(PluginStatus.DRAFT, PluginStatus.PENDING, PluginStatus.LISTED,
                PluginStatus.HIDDEN, PluginStatus.BLOCKED);
        this.status = PluginStatus.REMOVED;
        this.removedAt = Instant.now(Clock.systemUTC());
        this.removedBy = actor;
        this.removeReason = reason;
    }

        /** 幂等：重复释放保留首次的 name_released_at，不改写时间戳。 */
    public void releaseName(String actor, String reason) {
        requireNonBlank(actor, "actor");
        requireNonBlank(reason, "reason");
        requireStatus(PluginStatus.REMOVED);
        if (this.nameReleasedAt == null) {
            this.nameReleasedAt = Instant.now(Clock.systemUTC());
            this.nameReleasedBy = actor;
        }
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
