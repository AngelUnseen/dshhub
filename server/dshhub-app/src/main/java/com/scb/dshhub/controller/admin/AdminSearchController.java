package com.scb.dshhub.controller.admin;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.observability.RequestIdAccessor;
import jakarta.servlet.http.HttpServletRequest;
import com.scb.dshhub.search.SearchRebuildService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 搜索索引管理控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/search")
public class AdminSearchController extends BaseApiController {

    private final SearchRebuildService searchRebuildService;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;

    /**
     * 创建搜索索引管理控制器。
     */
    public AdminSearchController(ApiResponseFactory responseFactory,
                                 SearchRebuildService searchRebuildService,
                                 AuditLogService auditLogService,
                                 RequestIdAccessor requestIdAccessor) {
        super(responseFactory);
        this.searchRebuildService = searchRebuildService;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
    }

    /**
     * 重建全部搜索索引。
     */
    @PostMapping("/rebuild")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<Void> rebuildAll(@AuthenticationPrincipal PlatformPrincipal principal,
                                        HttpServletRequest httpRequest) {
        searchRebuildService.rebuildAll();
        auditLogService.record(
                principal.userId(),
                AuditAction.REBUILD_SEARCH_INDEX,
                "SEARCH_INDEX",
                null,
                requestIdAccessor.current(),
                httpRequest.getRemoteAddr(),
                httpRequest.getHeader("User-Agent"),
                AuditDetail.of("scope", "ALL")
        );
        return ok("response.success.updated", null);
    }
}
