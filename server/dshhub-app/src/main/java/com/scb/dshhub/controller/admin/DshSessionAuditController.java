package com.scb.dshhub.controller.admin;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.dshaudit.DshConversationResponse;
import com.scb.dshhub.dto.dshaudit.DshEventDetailResponse;
import com.scb.dshhub.dto.dshaudit.DshEventItemResponse;
import com.scb.dshhub.dto.dshaudit.DshEventStreamResponse;
import com.scb.dshhub.dto.dshaudit.DshReparseResponse;
import com.scb.dshhub.dto.dshaudit.DshSessionDetailResponse;
import com.scb.dshhub.dto.dshaudit.DshSessionListResponse;
import com.scb.dshhub.dto.dshaudit.DshTrajectoryRecordDetailResponse;
import com.scb.dshhub.dto.dshaudit.DshTrajectoryResponse;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.dshaudit.DshArchiveReader;
import com.scb.dshhub.service.dshaudit.DshSessionAuditAppService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话审计只读查询与下载接口 #2–#12：仅 AUDITOR / SUPER_ADMIN 可用，不对 API Token 开放。
 */
@RestController
@RequestMapping("/api/v1/admin/dsh-sessions")
@PreAuthorize("hasAnyRole('AUDITOR', 'SUPER_ADMIN')")
public class DshSessionAuditController extends BaseApiController {

    private final DshSessionAuditAppService service;

    public DshSessionAuditController(DshSessionAuditAppService service,
                                     ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.service = service;
    }

    /** #2 列表：只查库，不访问对象存储。 */
    @GetMapping
    @RateLimit(category = "dsh-audit-read", authenticated = 120, anonymous = 0)
    public ApiResponse<DshSessionListResponse> list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) List<String> userId,
            @RequestParam(required = false) String parseStatus,
            @RequestParam(required = false) Instant sessionStartFrom,
            @RequestParam(required = false) Instant sessionStartTo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        return ok("response.success.read", service.list(q, userId, parseStatus,
                sessionStartFrom, sessionStartTo, safePage, safeSize));
    }

    /** #3 详情元信息卡：只读库，写 VIEW_DSH_SESSION 审计。 */
    @GetMapping("/{id}")
    @RateLimit(category = "dsh-audit-read", authenticated = 120, anonymous = 0)
    public ApiResponse<DshSessionDetailResponse> detail(
            @PathVariable Long id,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request) {
        return ok("response.success.read", service.detail(id, principal.userId(),
                AuditRequestContext.from(request)));
    }

    /** #4 对话页签。 */
    @GetMapping("/{id}/conversation")
    @RateLimit(category = "dsh-audit-read", authenticated = 120, anonymous = 0)
    public ApiResponse<DshConversationResponse> conversation(
            @PathVariable Long id,
            @RequestParam(defaultValue = "0") int fromTurn,
            @RequestParam(defaultValue = "20") int turnLimit) {
        return ok("response.success.read", service.conversation(id,
                Math.max(0, fromTurn), bounded(turnLimit, 20, 50)));
    }

    /** #5 轨迹页签。 */
    @GetMapping("/{id}/trajectory")
    @RateLimit(category = "dsh-audit-read", authenticated = 120, anonymous = 0)
    public ApiResponse<DshTrajectoryResponse> trajectory(
            @PathVariable Long id,
            @RequestParam(defaultValue = "0") int fromTurn,
            @RequestParam(defaultValue = "20") int turnLimit) {
        return ok("response.success.read", service.trajectory(id,
                Math.max(0, fromTurn), bounded(turnLimit, 20, 50)));
    }

    /** #6 轨迹记录检查器。 */
    @GetMapping("/{id}/trajectory/records/{recordId}")
    @RateLimit(category = "dsh-audit-read", authenticated = 120, anonymous = 0)
    public ApiResponse<DshTrajectoryRecordDetailResponse> recordDetail(
            @PathVariable Long id,
            @PathVariable String recordId) {
        return ok("response.success.read", service.recordDetail(id, recordId));
    }

    @GetMapping("/{id}/event-stream")
    @RateLimit(category = "dsh-audit-read", authenticated = 120, anonymous = 0)
    public ApiResponse<DshEventStreamResponse> eventStream(@PathVariable Long id) {
        return ok("response.success.read", service.eventStream(id));
    }

    /** #7 原始事件列表。 */
    @GetMapping("/{id}/events")
    @RateLimit(category = "dsh-audit-read", authenticated = 120, anonymous = 0)
    public ApiResponse<DshEventListResponse> events(
            @PathVariable Long id,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        int safePage = Math.max(0, page);
        int safeSize = bounded(size, 50, 200);
        return ok("response.success.read", new DshEventListResponse(
                service.events(id, type, safePage, safeSize),
                service.eventCount(id, type), safePage, safeSize));
    }

    /** #8 单帧详情。 */
    @GetMapping("/{id}/events/{seq}")
    @RateLimit(category = "dsh-audit-read", authenticated = 120, anonymous = 0)
    public ApiResponse<DshEventDetailResponse> event(
            @PathVariable Long id,
            @PathVariable long seq) {
        return ok("response.success.read", service.event(id, seq));
    }

    /** #9 图片流式预览。 */
    @GetMapping("/{id}/attachments/preview")
    @RateLimit(category = "dsh-audit-preview", authenticated = 180, anonymous = 0)
    public ResponseEntity<InputStreamResource> preview(@PathVariable Long id, @RequestParam String entryPath) {
        var attachment = service.preview(id, entryPath);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, attachment.mediaType())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .body(attachmentBody(attachment));
    }

    /** #10 附件下载。 */
    @GetMapping("/{id}/attachments/download")
    @RateLimit(category = "dsh-audit-download", authenticated = 30, anonymous = 0)
    public ResponseEntity<InputStreamResource> downloadAttachment(
            @PathVariable Long id,
            @RequestParam String entryPath,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request) {
        DshArchiveReader.AttachmentStream attachment = service.downloadAttachment(
                id, entryPath, principal.userId(), AuditRequestContext.from(request));
        String fileName = safeFileName(entryPath.substring(entryPath.lastIndexOf('/') + 1));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, attachment.mediaType())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + fileName + "\"")
                .body(attachmentBody(attachment));
    }

    /** #11 归档包下载。 */
    @GetMapping("/{id}/archive")
    @RateLimit(category = "dsh-audit-download", authenticated = 30, anonymous = 0)
    public ResponseEntity<InputStreamResource> downloadArchive(
            @PathVariable Long id,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request) {
        InputStream archive = service.downloadArchive(id, principal.userId(),
                AuditRequestContext.from(request));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"dsh-session-" + service.safeSessionId(id) + ".zip\"")
                .body(new InputStreamResource(archive));
    }

    // Release the shared ZIP lease when Spring finishes writing the response.
    private InputStreamResource attachmentBody(DshArchiveReader.AttachmentStream attachment) {
        try {
            InputStream opened = attachment.open();
            return new InputStreamResource(new FilterInputStream(opened) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        attachment.close();
                    }
                }
            });
        } catch (IOException e) {
            attachment.close();
            throw new UncheckedIOException("Unable to open attachment", e);
        }
    }

    /** #12 重算核心字段（仅 SUPER_ADMIN）。 */
    @PostMapping("/{id}/reparse")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<DshReparseResponse> reparse(
            @PathVariable Long id,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request) {
        return ok("response.success.read", service.reparse(id, principal.userId(),
                AuditRequestContext.from(request)));
    }

    public record DshEventListResponse(
            List<DshEventItemResponse> items, long total, int page, int size) {}

    private int bounded(int value, int defaultValue, int max) {
        if (value <= 0) {
            return defaultValue;
        }
        return Math.min(max, value);
    }

    private String safeFileName(String name) {
        String cleaned = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (cleaned.isBlank()) {
            throw new DomainBadRequestException("error.dshSession.attachmentNotFound");
        }
        return cleaned;
    }
}
