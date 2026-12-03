package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PageResponse;
import com.iflytek.dshhub.dto.SkillSuiteBundleConfirmRequest;
import com.iflytek.dshhub.dto.SkillSuiteBundleOperationDetailResponse;
import com.iflytek.dshhub.dto.SkillSuiteBundleOperationPageResponse;
import com.iflytek.dshhub.dto.SkillSuiteBundleOperationResponse;
import com.iflytek.dshhub.dto.SkillSuiteBundleOperationSummaryResponse;
import com.iflytek.dshhub.dto.SkillSuiteBundlePreviewResponse;
import com.iflytek.dshhub.ratelimit.RateLimit;
import com.iflytek.dshhub.service.bundle.SkillSuiteBundleConfirmationAppService;
import com.iflytek.dshhub.service.bundle.SkillSuiteBundleOperationCommandService;
import com.iflytek.dshhub.service.bundle.SkillSuiteBundleOperationQueryService;
import com.iflytek.dshhub.service.bundle.SkillSuiteBundlePreviewAppService;
import com.iflytek.dshhub.service.bundle.SkillSuiteBundleResponseMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

/**
 * 技能套件包导入控制器。
 */
@RestController
@Tag(name = "Skill Suite Bundles")
@RequestMapping({"/api/v1/suite-bundles", "/api/web/suite-bundles"})
public class SkillSuiteBundleController extends BaseApiController {

    private final SkillSuiteBundlePreviewAppService previewService;
    private final SkillSuiteBundleConfirmationAppService confirmationService;
    private final SkillSuiteBundleOperationQueryService operationQueryService;
    private final SkillSuiteBundleOperationCommandService operationCommandService;
    private final SkillSuiteBundleResponseMapper responseMapper;

    /**
     * 创建技能套件包导入控制器。
     */
    public SkillSuiteBundleController(
            SkillSuiteBundlePreviewAppService previewService,
            SkillSuiteBundleConfirmationAppService confirmationService,
            SkillSuiteBundleOperationQueryService operationQueryService,
            SkillSuiteBundleOperationCommandService operationCommandService,
            SkillSuiteBundleResponseMapper responseMapper,
            ApiResponseFactory responseFactory
    ) {
        super(responseFactory);
        this.previewService = previewService;
        this.confirmationService = confirmationService;
        this.operationQueryService = operationQueryService;
        this.operationCommandService = operationCommandService;
        this.responseMapper = responseMapper;
    }

    /**
     * 预览套件包。
     */
    @PostMapping(value = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(
            operationId = "previewSkillSuiteBundle",
            summary = "Validate and preview one Suite Bundle archive",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true)
    )
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<SkillSuiteBundlePreviewResponse> preview(
            @RequestPart("file") MultipartFile file,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) throws IOException {
        return ok("response.success.read", responseMapper.toResponse(previewService.preview(
                file, userId, roles == null ? Map.of() : roles, platformRoles(principal))));
    }

    /**
     * 确认导入套件包。
     */
    @PostMapping("/previews/{previewToken}/confirm")
    @Operation(operationId = "confirmSkillSuiteBundle", summary = "Confirm one exact Suite Bundle preview")
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<SkillSuiteBundleOperationResponse> confirm(
            @PathVariable String previewToken,
            @RequestHeader("Idempotency-Key") String clientRequestId,
            @Valid @RequestBody SkillSuiteBundleConfirmRequest request,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", responseMapper.toResponse(confirmationService.confirm(
                previewToken, clientRequestId, request.warningDigest(), userId,
                roles == null ? Map.of() : roles, platformRoles(principal),
                principal != null && "api_token".equals(principal.oauthProvider()),
                principal == null ? null : principal.tokenCapabilities())));
    }

    /**
     * 查询导入操作详情。
     */
    @GetMapping("/operations/{operationId}")
    @Operation(operationId = "getSkillSuiteBundleOperation", summary = "Get one authorized Suite Bundle operation")
    public ApiResponse<SkillSuiteBundleOperationDetailResponse> getOperation(
            @PathVariable String operationId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", operationQueryService.get(
                operationId, userId, roles == null ? Map.of() : roles, platformRoles(principal)));
    }

    /**
     * 查询进行中的导入操作。
     */
    @GetMapping("/operations/active")
    @Operation(operationId = "listActiveSkillSuiteBundleOperations", summary = "List active Bundle operations started by the current user")
    public ApiResponse<PageResponse<SkillSuiteBundleOperationSummaryResponse>> listActiveOperations(
            @RequestAttribute("userId") String userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "12") int size
    ) {
        return ok("response.success.read", operationQueryService.listActive(userId, page, size));
    }

    /**
     * 查询我的导入操作。
     */
    @GetMapping("/operations/mine")
    @Operation(operationId = "listMySkillSuiteBundleOperations", summary = "List current and completed Bundle operations started by the current user")
    public ApiResponse<SkillSuiteBundleOperationPageResponse> listMyOperations(
            @RequestAttribute("userId") String userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "12") int size
    ) {
        return ok("response.success.read", operationQueryService.listMine(userId, page, size));
    }

    /**
     * 取消导入操作。
     */
    @PostMapping("/operations/{operationId}/cancel")
    @Operation(operationId = "cancelSkillSuiteBundleOperation", summary = "Cancel one active Suite Bundle operation")
    public ApiResponse<SkillSuiteBundleOperationResponse> cancelOperation(
            @PathVariable String operationId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated", operationCommandService.cancel(
                operationId, userId, roles == null ? Map.of() : roles, platformRoles(principal)));
    }

    /**
     * 重试导入操作。
     */
    @PostMapping("/operations/{operationId}/retry")
    @Operation(operationId = "retrySkillSuiteBundleOperation", summary = "Retry one blocked Suite Bundle operation")
    public ApiResponse<SkillSuiteBundleOperationResponse> retryOperation(
            @PathVariable String operationId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated", operationCommandService.retry(
                operationId, userId, roles == null ? Map.of() : roles, platformRoles(principal)));
    }

    /**
     * 获取平台角色。
     */
    private Set<String> platformRoles(PlatformPrincipal principal) {
        return principal == null || principal.platformRoles() == null
                ? Set.of()
                : principal.platformRoles();
    }
}
