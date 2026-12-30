package com.scb.dshhub.service.dshaudit;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.dshaudit.DshSession;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.dshaudit.DshConversationResponse;
import com.scb.dshhub.dto.dshaudit.DshEventDetailResponse;
import com.scb.dshhub.dto.dshaudit.DshEventItemResponse;
import com.scb.dshhub.dto.dshaudit.DshEventStreamResponse;
import com.scb.dshhub.dto.dshaudit.DshReparseResponse;
import com.scb.dshhub.dto.dshaudit.DshSessionDetailResponse;
import com.scb.dshhub.dto.dshaudit.DshSessionListResponse;
import com.scb.dshhub.dto.dshaudit.DshSessionListStatsResponse;
import com.scb.dshhub.dto.dshaudit.DshSessionSummaryResponse;
import com.scb.dshhub.dto.dshaudit.DshTrajectoryRecordDetailResponse;
import com.scb.dshhub.dto.dshaudit.DshTrajectoryResponse;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.repository.DshSessionQueryRepository;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.InputStream;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 会话审计查询与下载的应用服务：编排库内查询、读时投影、缓存失效与审计留痕。 */
@Service
public class DshSessionAuditAppService {

    private final DshSessionQueryRepository queryRepository;
    private final DshArchiveReader reader;
    private final DshSessionProjector projector;
    private final DshSessionCoreExtractor extractor;
    private final ObjectStorageService storage;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIds;

    public DshSessionAuditAppService(DshSessionQueryRepository queryRepository,
                                     DshArchiveReader reader,
                                     DshSessionProjector projector,
                                     DshSessionCoreExtractor extractor,
                                     ObjectStorageService storage,
                                     AuditLogService auditLogService,
                                     RequestIdAccessor requestIds) {
        this.queryRepository = queryRepository;
        this.reader = reader;
        this.projector = projector;
        this.extractor = extractor;
        this.storage = storage;
        this.auditLogService = auditLogService;
        this.requestIds = requestIds;
    }

    public DshSessionListResponse list(String q, List<String> userIds, String parseStatus,
                                       Instant sessionStartFrom, Instant sessionStartTo,
                                       int page, int size) {
        List<DshSession> rows = queryRepository.search(q, userIds, parseStatus,
                sessionStartFrom, sessionStartTo, page, size);
        long total = queryRepository.count(q, userIds, parseStatus, sessionStartFrom, sessionStartTo);
        DshSessionListStatsResponse stats = queryRepository.stats(q, userIds, parseStatus,
                sessionStartFrom, sessionStartTo);
        Set<String> ids = new HashSet<>();
        rows.forEach(row -> ids.add(row.getUserId()));
        Map<String, String> names = queryRepository.userDisplayNames(ids);
        return new DshSessionListResponse(
                rows.stream().map(row -> summary(row, names.get(row.getUserId()))).toList(),
                total, page, size, stats);
    }

    public DshSessionDetailResponse detail(Long id, String actor, AuditRequestContext auditContext) {
        DshSession session = require(id);
        boolean archiveAvailable = session.getSessionObjectKey() != null
                && storage.exists(session.getSessionObjectKey());
        String name = queryRepository.userDisplayNames(List.of(session.getUserId()))
                .get(session.getUserId());
        DshSessionSummaryResponse summary = summary(session, name);
        Long durationMs = session.getFirstTurnStartAt() != null && session.getLastTurnEndAt() != null
                ? Math.max(0, java.time.Duration.between(session.getFirstTurnStartAt(),
                        session.getLastTurnEndAt()).toMillis())
                : null;
        recordAudit(actor, AuditAction.VIEW_DSH_SESSION, session, auditContext, null);
        return new DshSessionDetailResponse(
                summary.id(), summary.sessionId(), summary.title(), summary.displayTitle(),
                summary.userId(), summary.userName(), summary.dshApplicationVersion(),
                summary.firstTurnStartAt(), summary.sessionReceivedAt(),
                summary.parseStatus(), summary.parseError(),
                session.getLastTurnEndAt(), durationMs, session.getTotalTokens(),
                session.getSessionObjectKey(), archiveAvailable);
    }

    public DshConversationResponse conversation(Long id, int fromTurn, int turnLimit) {
        return projector.conversation(readArchive(id), fromTurn, turnLimit);
    }

    public DshTrajectoryResponse trajectory(Long id, int fromTurn, int turnLimit) {
        return projector.trajectory(readArchive(id), fromTurn, turnLimit);
    }

    public DshTrajectoryRecordDetailResponse recordDetail(Long id, String recordId) {
        DshTrajectoryRecordDetailResponse detail = projector.recordDetail(readArchive(id), recordId);
        if (detail == null) {
            throw new DomainNotFoundException("error.dshSession.notFound");
        }
        return detail;
    }

    public DshEventStreamResponse eventStream(Long id) {
        return projector.eventStream(readArchive(id));
    }

    public List<DshEventItemResponse> events(Long id, String type, int page, int size) {
        return projector.eventItems(readArchive(id), type, page, size);
    }

    public long eventCount(Long id, String type) {
        return projector.eventCount(readArchive(id), type);
    }

    public DshEventDetailResponse event(Long id, long seq) {
        DshEventDetailResponse detail = projector.eventDetail(readArchive(id), seq);
        if (detail == null) {
            throw new DomainNotFoundException("error.dshSession.notFound");
        }
        return detail;
    }

    public DshArchiveReader.AttachmentStream preview(Long id, String entryPath) {
        var stream = reader.extractAttachment(requireArchiveKey(id), entryPath);
        try {
            if (stream.isImage()) return stream;
        } catch (java.io.IOException ignored) {
            // Reject unreadable image headers.
        }
        stream.close();
        throw new com.scb.dshhub.domain.shared.exception.DomainBadRequestException(
                "error.dshSession.attachmentNotFound");
    }

    public DshArchiveReader.AttachmentStream downloadAttachment(Long id, String entryPath,
                                                                String actor, AuditRequestContext auditContext) {
        DshSession session = require(id);
        DshArchiveReader.AttachmentStream stream = reader.extractAttachment(
                session.getSessionObjectKey(), entryPath);
        try {
            recordAudit(actor, AuditAction.DOWNLOAD_DSH_SESSION_ATTACHMENT, session, auditContext, entryPath);
            return stream;
        } catch (RuntimeException e) {
            stream.close();
            throw e;
        }
    }

    public InputStream downloadArchive(Long id, String actor, AuditRequestContext auditContext) {
        DshSession session = require(id);
        InputStream stream = reader.openArchive(session.getSessionObjectKey());
        recordAudit(actor, AuditAction.DOWNLOAD_DSH_SESSION_ARCHIVE, session, auditContext, null);
        return stream;
    }

    public String safeSessionId(Long id) {
        return require(id).getSessionId().replaceAll("[^A-Za-z0-9._-]", "_");
    }

    @Transactional
    public DshReparseResponse reparse(Long id, String actor, AuditRequestContext auditContext) {
        DshSession session = require(id);
        String objectKey = session.getSessionObjectKey();
        if (objectKey == null || objectKey.isBlank() || !storage.exists(objectKey)) {
            throw new DomainNotFoundException("error.dshSession.archiveUnavailable");
        }
        DshArchiveReader.ParsedSession parsed = reader.read(objectKey);
        DshSessionCoreExtractor.ArchiveCore core = extractor.extractFromParsed(
                parsed.sessionId(), parsed.header(), parsed.events());
        session.applyArchive(session.getDshApplicationVersion(), core.title(),
                core.firstTurnStartAt(), core.lastTurnEndAt(),
                core.totalTokens(), objectKey, session.getSessionReceivedAt(),
                core.coreParseFailed() ? DshSession.STATUS_FAILED : DshSession.STATUS_PARSED,
                core.parseError());
        reader.invalidate(objectKey);
        recordAudit(actor, AuditAction.REPARSE_DSH_SESSION, session, auditContext, null);
        return new DshReparseResponse(session.getId(), session.getParseStatus(), session.getTotalTokens());
    }

    private DshArchiveReader.ParsedSession readArchive(Long id) {
        return reader.read(requireArchiveKey(id));
    }

    private String requireArchiveKey(Long id) {
        DshSession session = require(id);
        if (session.getSessionObjectKey() == null || session.getSessionObjectKey().isBlank()) {
            throw new DomainNotFoundException("error.dshSession.archiveUnavailable");
        }
        return session.getSessionObjectKey();
    }

    private DshSession require(Long id) {
        return queryRepository.findById(id)
                .orElseThrow(() -> new DomainNotFoundException("error.dshSession.notFound"));
    }

    private DshSessionSummaryResponse summary(DshSession session, String userName) {
        return new DshSessionSummaryResponse(
                session.getId(),
                session.getSessionId(),
                session.getTitle(),
                displayTitle(session),
                session.getUserId(),
                userName,
                session.getDshApplicationVersion(),
                session.getFirstTurnStartAt(),
                session.getSessionReceivedAt(),
                session.getParseStatus(),
                session.getParseError());
    }

    private String displayTitle(DshSession session) {
        if (session.getTitle() != null && !session.getTitle().isBlank()) {
            return session.getTitle();
        }
        return session.getSessionId();
    }

    private String sha256FromKey(String key) {
        if (key == null || !key.endsWith(".zip")) {
            return null;
        }
        int slash = key.lastIndexOf('/');
        return slash < 0 ? null : key.substring(slash + 1, key.length() - 4);
    }

    private void recordAudit(String actor, AuditAction action, DshSession session,
                             AuditRequestContext auditContext, String entryPath) {
        auditLogService.record(actor, action, "DSH_SESSION", session.getId(),
                requestIds.current(),
                auditContext != null ? auditContext.clientIp() : null,
                auditContext != null ? auditContext.userAgent() : null,
                AuditDetail.builder()
                        .put("sessionId", session.getSessionId())
                        .put("userId", session.getUserId())
                        .put("sha256", sha256FromKey(session.getSessionObjectKey()))
                        .put("entryPath", entryPath)
                        .build());
    }
}
