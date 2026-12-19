package com.scb.dshhub.domain.plugin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 插件头像私有暂存：上传成功不等于生效。
 *
 * <p>与 {@code skill_avatar_upload} 同形（私有对象键、归属人独占、24 小时过期、按引用消费），
 * 差异只有绑定列：技能侧绑定头像候选，插件侧头像随一次发布生效，因此绑定到版本。
 * 受理时由版本消费（{@link #consume(Long)}），上架时才复制进公开图标存储。
 */
@Entity
@Table(name = "plugin_avatar_upload")
public class PluginAvatarUpload {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "uploaded_by", nullable = false, length = 128)
    private String uploadedBy;

    /** 私有暂存键 {@code plugin-avatars/uploads/{uuid}.png}；清理后置空。 */
    @Column(name = "object_key", length = 512)
    private String objectKey;

    @Column(name = "content_sha256", nullable = false, length = 64)
    private String contentSha256;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** 受理时消费该上传的版本；为空即未被引用的暂存图，过期后清理。 */
    @Column(name = "plugin_version_id")
    private Long pluginVersionId;

    protected PluginAvatarUpload() {
    }

    public PluginAvatarUpload(String id, String uploadedBy, String objectKey, String sha256,
                              Instant expiresAt) {
        this.id = id;
        this.uploadedBy = uploadedBy;
        this.objectKey = objectKey;
        this.contentSha256 = sha256;
        this.expiresAt = expiresAt;
    }

    public String getId() {
        return id;
    }

    public String getUploadedBy() {
        return uploadedBy;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public String getContentSha256() {
        return contentSha256;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Long getPluginVersionId() {
        return pluginVersionId;
    }

    /** 绑定到受理后的版本；同一上传只能被一个版本消费。 */
    public void consume(Long pluginVersionId) {
        this.pluginVersionId = pluginVersionId;
    }

    public void clearObjectKey() {
        this.objectKey = null;
    }
}
