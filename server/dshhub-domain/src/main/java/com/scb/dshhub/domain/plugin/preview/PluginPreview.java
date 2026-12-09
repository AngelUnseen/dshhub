package com.scb.dshhub.domain.plugin.preview;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;

/**
 * 插件发布预检冻结行。
 *
 * <p>这一行是 publish 的唯一事实来源：包坐标（{@code name@version}）、制品指纹
 * （{@link #sha512}、{@link #sizeBytes}）、制品位置（{@link #tarballKey}）都在
 * preview 时一次落定，publish 不再解包、不再克隆、不再读请求里的版本字段。
 *
 * <p><b>没有状态列</b>：「是否被引用」由 {@code plugin_version.staged_tarball_key}
 * 反查决定。加一个 {@code state} 会在版本被硬删除后失真，而引用关系不会。
 *
 * <p>{@link #tarballKey} 是裸对象 key，<b>不得</b>出现在日志、错误体、审计 detail
 * 或预签名 URL 里（决策定稿 §四「不外溢」）；对外只暴露它本身作为 opaque 的 fileId。
 */
@Entity
@Table(name = "plugin_preview")
public class PluginPreview {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "actor_id", nullable = false, length = 128)
    private String actorId;

    /**
     * 预检时选定的空间。<b>可为空</b>：预检只回答「包坐标 / 指纹 / 字节在哪」，
     * 与空间无关——同一份制品落到哪个空间是 publish 时才决定的事。
     */
    @Column(name = "namespace_id")
    private Long namespaceId;

    /**
     * 存取按 {@link PluginPreviewSourceType#dbValue()} 走（见 {@link PluginPreviewSourceTypeConverter}）：
     * 表上的检查约束只认小写，{@code @Enumerated(STRING)} 会写成大写并撞约束。
     */
    @Convert(converter = PluginPreviewSourceTypeConverter.class)
    @Column(name = "source_type", nullable = false, length = 8)
    private PluginPreviewSourceType sourceType;

    @Column(nullable = false, length = 128)
    private String sha512;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "package_name", nullable = false, length = 214)
    private String packageName;

    @Column(nullable = false, length = 64)
    private String version;

    @Column(name = "tarball_key", nullable = false, length = 512, unique = true)
    private String tarballKey;

    @Column(name = "git_branch", length = 255)
    private String gitBranch;

    @Column(name = "git_commit", length = 64)
    private String gitCommit;

    @Column(name = "metadata_json", columnDefinition = "TEXT")
    private String metadataJson;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    protected PluginPreview() {
    }

    private PluginPreview(String actorId, Long namespaceId, PluginPreviewSourceType sourceType,
                          String sha512, long sizeBytes, String packageName, String version,
                          String tarballKey, String gitBranch, String gitCommit,
                          String metadataJson, Instant createdAt, Instant expiresAt) {
        this.actorId = Objects.requireNonNull(actorId, "actorId");
        this.namespaceId = namespaceId;
        this.sourceType = Objects.requireNonNull(sourceType, "sourceType");
        this.sha512 = Objects.requireNonNull(sha512, "sha512");
        this.sizeBytes = sizeBytes;
        this.packageName = Objects.requireNonNull(packageName, "packageName");
        this.version = Objects.requireNonNull(version, "version");
        this.tarballKey = Objects.requireNonNull(tarballKey, "tarballKey");
        this.gitBranch = gitBranch;
        this.gitCommit = gitCommit;
        this.metadataJson = metadataJson;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
    }

    /** 写入一条预检行；时间由调用方从 {@code Clock} 取，便于测试与回放。 */
    public static PluginPreview newPreview(String actorId,
                                           PluginPreviewSourceType sourceType, String sha512,
                                           long sizeBytes, String packageName, String version,
                                           String tarballKey, String gitBranch, String gitCommit,
                                           String metadataJson, Instant createdAt, Instant expiresAt) {
        return new PluginPreview(actorId, null, sourceType, sha512, sizeBytes, packageName,
                version, tarballKey, gitBranch, gitCommit, metadataJson, createdAt, expiresAt);
    }

    public Long getId() {
        return id;
    }

    public String getActorId() {
        return actorId;
    }

    public Long getNamespaceId() {
        return namespaceId;
    }

    public PluginPreviewSourceType getSourceType() {
        return sourceType;
    }

    public String getSha512() {
        return sha512;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public String getPackageName() {
        return packageName;
    }

    public String getVersion() {
        return version;
    }

    public String getTarballKey() {
        return tarballKey;
    }

    public String getGitBranch() {
        return gitBranch;
    }

    public String getGitCommit() {
        return gitCommit;
    }

    public String getMetadataJson() {
        return metadataJson;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    /**
     * 归属校验（决策定稿 §四「归属」）：只看 actor。
     *
     * <p>预检行不再绑定空间——预检不带空间，同一个 fileId 落到哪个空间由 publish 的
     * {@code requireWritableNamespace} 决定。跨 actor（别人的 fileId）仍然拒绝。
     */
    public boolean isOwnedBy(String actorId) {
        return Objects.equals(this.actorId, actorId);
    }

    /** 失效判定；清理任务与 publish 都要用同一口径，避免两处各写一个 {@code isBefore}。 */
    public boolean isExpiredAt(Instant now) {
        return expiresAt.isBefore(now) || expiresAt.equals(now);
    }
}
