package com.iflytek.dshhub.controller.admin;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.audit.AuditDetail;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import jakarta.servlet.http.HttpServletRequest;
import com.iflytek.dshhub.search.SearchRebuildService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Administrative maintenance endpoints for search-index operations reserved for super administrators.
 */
@RestController
@RequestMapping("/api/v1/admin/search")
public class AdminSearchController extends BaseApiController {

    private final SearchRebuildService searchRebuildService;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;

    public AdminSearchController(ApiResponseFactory responseFactory,
                                 SearchRebuildService searchRebuildService,
                                 AuditLogService auditLogService,
                                 RequestIdAccessor requestIdAccessor) {
        super(responseFactory);
        this.searchRebuildService = searchRebuildService;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
    }

    @PostMapping("/rebuild")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<Void> rebuildAll(@AuthenticationPrincipal PlatformPrincipal principal,
                                        HttpServletRequest httpRequest) {
        searchRebuildService.rebuildAll();
        auditLogService.record(
                principal.userId(),
                "REBUILD_SEARCH_INDEX",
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
