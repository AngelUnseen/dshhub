package com.scb.dshhub.domain.clientdownload;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;

/**
 * One uploaded installer package.
 *
 * <p>{@code published} is the only flag the landing page reads: at most one row per platform may
 * carry it, which the database enforces with a partial unique index. Retired versions stay in the
 * table so the backstage can show history and roll back by publishing an older build again.
 */
@Entity
@Table(name = "client_download")
public class ClientDownload {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "platform_id", length = 32, nullable = false)
    private String platformId;

    @Column(name = "version", length = 64, nullable = false)
    private String version;

    @Column(name = "file_name", length = 255, nullable = false)
    private String fileName;

    @Column(name = "object_key", length = 512, nullable = false)
    private String objectKey;

    @Column(name = "content_type", length = 128, nullable = false)
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "sha256", length = 64)
    private String sha256;

    @Column(name = "release_notes")
    private String releaseNotes;

    @Column(name = "published", nullable = false)
    private boolean published;

    @Column(name = "download_count", nullable = false)
    private long downloadCount;

    @Column(name = "released_at", nullable = false)
    private LocalDate releasedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "created_by", length = 128)
    private String createdBy;

    protected ClientDownload() {
    }

    public ClientDownload(String platformId,
                          String version,
                          String fileName,
                          String objectKey,
                          String contentType,
                          long sizeBytes,
                          String sha256,
                          String releaseNotes,
                          LocalDate releasedAt,
                          boolean published,
                          String createdBy) {
        this.platformId = platformId;
        this.version = version;
        this.fileName = fileName;
        this.objectKey = objectKey;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
        this.sha256 = sha256;
        this.releaseNotes = releaseNotes;
        this.releasedAt = releasedAt;
        this.published = published;
        this.createdBy = createdBy;
        this.downloadCount = 0;
    }

    @PrePersist
    protected void onCreate() {
        createdAt = Instant.now(Clock.systemUTC());
    }

    /** Going live; the caller is responsible for retiring the previous live row first. */
    public void publish() {
        this.published = true;
    }

    public void unpublish() {
        this.published = false;
    }

    public Long getId() {
        return id;
    }

    public String getPlatformId() {
        return platformId;
    }

    public String getVersion() {
        return version;
    }

    public String getFileName() {
        return fileName;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public String getContentType() {
        return contentType;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public String getSha256() {
        return sha256;
    }

    public String getReleaseNotes() {
        return releaseNotes;
    }

    public boolean isPublished() {
        return published;
    }

    public long getDownloadCount() {
        return downloadCount;
    }

    public LocalDate getReleasedAt() {
        return releasedAt;
    }

    public String getCreatedBy() {
        return createdBy;
    }
}
