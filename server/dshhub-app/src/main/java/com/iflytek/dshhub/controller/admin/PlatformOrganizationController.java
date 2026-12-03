package com.iflytek.dshhub.controller.admin;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.OrganizationCreateRequest;
import com.iflytek.dshhub.dto.OrganizationCreateResponse;
import com.iflytek.dshhub.service.PlatformOrganizationCreateAppService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台组织管理控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/organizations")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class PlatformOrganizationController extends BaseApiController {

    private final PlatformOrganizationCreateAppService appService;

    /**
     * 创建平台组织管理控制器。
     */
    public PlatformOrganizationController(
            PlatformOrganizationCreateAppService appService,
            ApiResponseFactory responseFactory
    ) {
        super(responseFactory);
        this.appService = appService;
    }

    /**
     * 创建组织。
     */
    @PostMapping
    @Operation(operationId = "createOrganization", summary = "Create an organization with an initial owner")
    public ApiResponse<OrganizationCreateResponse> create(
            @Valid @RequestBody OrganizationCreateRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", appService.create(request, principal.userId()));
    }
}
