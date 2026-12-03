package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.LoginConnectionSummaryResponse;
import com.iflytek.dshhub.dto.OrganizationDetailResponse;
import com.iflytek.dshhub.dto.OrganizationSummaryResponse;
import com.iflytek.dshhub.dto.PageResponse;
import com.iflytek.dshhub.service.OrganizationPortalQueryAppService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 组织查询控制器。
 */
@RestController
@RequestMapping("/api/v1/organizations")
@PreAuthorize("isAuthenticated()")
public class OrganizationController extends BaseApiController {

    private final OrganizationPortalQueryAppService organizationQueryAppService;

    /**
     * 创建组织查询控制器。
     */
    public OrganizationController(
            OrganizationPortalQueryAppService organizationQueryAppService,
            ApiResponseFactory responseFactory
    ) {
        super(responseFactory);
        this.organizationQueryAppService = organizationQueryAppService;
    }

    /**
     * 列出组织。
     */
    @GetMapping
    public ApiResponse<PageResponse<OrganizationSummaryResponse>> listOrganizations(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok(
                "response.success.read",
                organizationQueryAppService.listOrganizations(principal.userId(), page, size)
        );
    }

    /**
     * 获取组织详情。
     */
    @GetMapping("/{organizationId}")
    public ApiResponse<OrganizationDetailResponse> getOrganization(
            @PathVariable String organizationId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok(
                "response.success.read",
                organizationQueryAppService.getOrganization(organizationId, principal.userId())
        );
    }

    /**
     * 列出登录连接。
     */
    @GetMapping("/{organizationId}/login-connections")
    public ApiResponse<PageResponse<LoginConnectionSummaryResponse>> listLoginConnections(
            @PathVariable String organizationId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok(
                "response.success.read",
                organizationQueryAppService.listLoginConnections(
                        organizationId,
                        principal.userId(),
                        page,
                        size
                )
        );
    }
}
