package com.iflytek.dshhub.controller.admin;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.user.ProfileReviewService;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PageResponse;
import com.iflytek.dshhub.dto.ProfileReviewMutationResponse;
import com.iflytek.dshhub.dto.ProfileReviewRejectRequest;
import com.iflytek.dshhub.dto.ProfileReviewSummaryResponse;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.AdminProfileReviewAppService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 用户资料变更审核控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/profile-reviews")
public class AdminProfileReviewController extends BaseApiController {

    private final AdminProfileReviewAppService appService;
    private final ProfileReviewService reviewService;
    private final RequestIdAccessor requestIdAccessor;

    /**
     * 创建用户资料变更审核控制器。
     */
    public AdminProfileReviewController(ApiResponseFactory responseFactory,
                                        AdminProfileReviewAppService appService,
                                        ProfileReviewService reviewService,
                                        RequestIdAccessor requestIdAccessor) {
        super(responseFactory);
        this.appService = appService;
        this.reviewService = reviewService;
        this.requestIdAccessor = requestIdAccessor;
    }

    /**
     * 查询资料变更申请。
     */
    @GetMapping
    @PreAuthorize("hasAnyRole('USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<PageResponse<ProfileReviewSummaryResponse>> list(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "DESC") String sortDirection) {
        return ok("response.success", appService.list(status, page, size, sortDirection));
    }

    /**
     * 批准资料变更。
     */
    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAnyRole('USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<ProfileReviewMutationResponse> approve(
            @PathVariable Long id,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest httpRequest) {
        var result = reviewService.approve(
                id,
                principal.userId(),
                requestIdAccessor.current(),
                resolveClientIp(httpRequest),
                httpRequest.getHeader("User-Agent"));
        return ok("response.success.updated",
                new ProfileReviewMutationResponse(result.getId(), result.getStatus().name()));
    }

    /**
     * 驳回资料变更。
     */
    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAnyRole('USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<ProfileReviewMutationResponse> reject(
            @PathVariable Long id,
            @Valid @RequestBody ProfileReviewRejectRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest httpRequest) {
        var result = reviewService.reject(
                id,
                principal.userId(),
                request.comment(),
                requestIdAccessor.current(),
                resolveClientIp(httpRequest),
                httpRequest.getHeader("User-Agent"));
        return ok("response.success.updated",
                new ProfileReviewMutationResponse(result.getId(), result.getStatus().name()));
    }

    /**
     * 获取客户端地址。
     */
    private String resolveClientIp(HttpServletRequest request) {
        var ip = request.getHeader("X-Forwarded-For");
        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getHeader("X-Real-IP");
        }
        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getRemoteAddr();
        }
        if (ip != null && ip.contains(",")) {
            ip = ip.split(",")[0].trim();
        }
        return ip;
    }
}
