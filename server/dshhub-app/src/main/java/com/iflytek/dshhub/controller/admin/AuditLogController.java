package com.iflytek.dshhub.controller.admin;

import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.AuditLogItemResponse;
import com.iflytek.dshhub.dto.PageResponse;
import com.iflytek.dshhub.service.AdminAuditLogAppService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;

/**
 * 审计日志查询控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/audit-logs")
public class AuditLogController extends BaseApiController {

    private final AdminAuditLogAppService adminAuditLogAppService;

    /**
     * 创建审计日志查询控制器。
     */
    public AuditLogController(AdminAuditLogAppService adminAuditLogAppService,
                              ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.adminAuditLogAppService = adminAuditLogAppService;
    }

    /**
     * 查询审计日志。
     */
    @GetMapping
    @PreAuthorize("hasAnyRole('AUDITOR', 'SUPER_ADMIN')")
    public ApiResponse<PageResponse<AuditLogItemResponse>> listAuditLogs(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String requestId,
            @RequestParam(required = false) String ipAddress,
            @RequestParam(required = false) String resourceType,
            @RequestParam(required = false) String resourceId,
            @RequestParam(required = false) Instant startTime,
            @RequestParam(required = false) Instant endTime) {
        return ok("response.success.read", adminAuditLogAppService.listAuditLogs(
                page,
                size,
                userId,
                action,
                requestId,
                ipAddress,
                resourceType,
                resourceId,
                startTime,
                endTime));
    }
}
