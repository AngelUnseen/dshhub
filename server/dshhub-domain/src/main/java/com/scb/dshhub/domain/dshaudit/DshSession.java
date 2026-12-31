package com.scb.dshhub.domain.dshaudit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;

/**
 * 会话审计的单行摘要：只存列表展示、token 汇总与当前归档指针。
 * 对话、轨迹、原始事件与附件等正文按需从对象存储中的 ZIP 读时投影，不落库。
 */
@Entity
@Table(name = "dsh_session")
public class DshSession {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_PARSED = "PARSED";
    public static final String STATUS_FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", length = 128, nullable = false)
    private String userId;

    @Column(name = "session_id", length = 160, nullable = false)
    private String sessionId;

    @Column(name = "title", length = 1024)
    private String title;

    @Column(name = "dsh_application_version", length = 64)
    private String dshApplicationVersion;

    @Column(name = "first_turn_start_at")
    private Instant firstTurnStartAt;

    @Column(name = "last_turn_end_at")
    private Instant lastTurnEndAt;

    @Column(name = "total_tokens", nullable = false)
    private long totalTokens;

    @Column(name = "session_object_key", length = 512)
    private String sessionObjectKey;

    @Column(name = "session_received_at")
    private Instant sessionReceivedAt;

    @Column(name = "parse_status", length = 16, nullable = false)
    private String parseStatus = STATUS_PENDING;

    @Column(name = "parse_error", length = 512)
    private String parseError;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected DshSession() {
    }

    public DshSession(String userId, String sessionId) {
        this.userId = userId;
        this.sessionId = sessionId;
    }

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now(Clock.systemUTC());
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now(Clock.systemUTC());
    }

    public void applyArchive(String dshApplicationVersion,
                             String title,
                             Instant firstTurnStartAt,
                             Instant lastTurnEndAt,
                             long totalTokens,
                             String sessionObjectKey,
                             Instant sessionReceivedAt,
                             String parseStatus,
                             String parseError) {
        this.dshApplicationVersion = dshApplicationVersion;
        this.title = title;
        this.firstTurnStartAt = firstTurnStartAt;
        this.lastTurnEndAt = lastTurnEndAt;
        this.totalTokens = totalTokens;
        this.sessionObjectKey = sessionObjectKey;
        this.sessionReceivedAt = sessionReceivedAt;
        this.parseStatus = parseStatus;
        this.parseError = parseError;
    }

    public Long getId() { return id; }
    public String getUserId() { return userId; }
    public String getSessionId() { return sessionId; }
    public String getTitle() { return title; }
    public String getDshApplicationVersion() { return dshApplicationVersion; }
    public Instant getFirstTurnStartAt() { return firstTurnStartAt; }
    public Instant getLastTurnEndAt() { return lastTurnEndAt; }
    public long getTotalTokens() { return totalTokens; }
    public String getSessionObjectKey() { return sessionObjectKey; }
    public Instant getSessionReceivedAt() { return sessionReceivedAt; }
    public String getParseStatus() { return parseStatus; }
    public String getParseError() { return parseError; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
