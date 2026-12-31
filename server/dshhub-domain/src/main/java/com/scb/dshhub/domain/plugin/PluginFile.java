package com.scb.dshhub.domain.plugin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;

/**
 * 一个插件版本的成员文件；与 {@code SkillFile} 同列同形。
 *
 * <p>对象键由 {@code plugins/{pluginId}/{versionId}/{path}} 生成，与技能侧
 * {@code skills/{skillId}/{versionId}/{path}} 对齐。删除时按本行 {@code storageKey}
 * 逐个删除，不做前缀扫描，因此 v1 存量键也能正常清理。
 */
@Entity
@Table(name = "plugin_file")
public class PluginFile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "version_id", nullable = false)
    private Long versionId;

    @Column(name = "file_path", nullable = false, length = 500)
    private String filePath;

    @Column(name = "file_size", nullable = false)
    private Long fileSize;

    @Column(name = "content_type", length = 100)
    private String contentType;

    @Column(length = 64)
    private String sha256;

    @Column(name = "storage_key", nullable = false, length = 500)
    private String storageKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PluginFile() {
    }

    /**
     * 建一条成员文件记录。
     */
    public PluginFile(Long versionId, String filePath, Long fileSize, String contentType,
                      String sha256, String storageKey) {
        this.versionId = versionId;
        this.filePath = filePath;
        this.fileSize = fileSize;
        this.contentType = contentType;
        this.sha256 = sha256;
        this.storageKey = storageKey;
    }

    /**
     * 写入创建时间。
     */
    @PrePersist
    protected void onCreate() {
        createdAt = Instant.now(Clock.systemUTC());
    }

    public Long getId() {
        return id;
    }

    public Long getVersionId() {
        return versionId;
    }

    public String getFilePath() {
        return filePath;
    }

    public Long getFileSize() {
        return fileSize;
    }

    public String getContentType() {
        return contentType;
    }

    public String getSha256() {
        return sha256;
    }

    public String getStorageKey() {
        return storageKey;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
