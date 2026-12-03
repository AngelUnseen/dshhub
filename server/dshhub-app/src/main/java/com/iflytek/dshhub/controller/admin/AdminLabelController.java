package com.iflytek.dshhub.controller.admin;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.AdminLabelCreateRequest;
import com.iflytek.dshhub.dto.AdminLabelUpdateRequest;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.LabelDefinitionResponse;
import com.iflytek.dshhub.dto.LabelSortOrderUpdateRequest;
import com.iflytek.dshhub.dto.MessageResponse;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.LabelAdminAppService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 平台标签管理控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/labels")
public class AdminLabelController extends BaseApiController {

    private final LabelAdminAppService labelAdminAppService;

    /**
     * 创建平台标签管理控制器。
     */
    public AdminLabelController(LabelAdminAppService labelAdminAppService,
                                ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.labelAdminAppService = labelAdminAppService;
    }

    /**
     * 列出标签。
     */
    @GetMapping
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<List<LabelDefinitionResponse>> listLabels() {
        return ok("response.success.read", labelAdminAppService.listAll());
    }

    /**
     * 创建标签。
     */
    @PostMapping
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<LabelDefinitionResponse> createLabel(@Valid @RequestBody AdminLabelCreateRequest request,
                                                            @AuthenticationPrincipal PlatformPrincipal principal,
                                                            HttpServletRequest httpRequest) {
        return ok("response.success.created",
                labelAdminAppService.create(request, principal.userId(), AuditRequestContext.from(httpRequest)));
    }

    /**
     * 更新标签。
     */
    @PutMapping("/{slug}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<LabelDefinitionResponse> updateLabel(@PathVariable String slug,
                                                            @Valid @RequestBody AdminLabelUpdateRequest request,
                                                            @AuthenticationPrincipal PlatformPrincipal principal,
                                                            HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                labelAdminAppService.update(slug, request, principal.userId(), AuditRequestContext.from(httpRequest)));
    }

    /**
     * 删除标签。
     */
    @DeleteMapping("/{slug}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<MessageResponse> deleteLabel(@PathVariable String slug,
                                                    @AuthenticationPrincipal PlatformPrincipal principal,
                                                    HttpServletRequest httpRequest) {
        labelAdminAppService.delete(slug, principal.userId(), AuditRequestContext.from(httpRequest));
        return ok("response.success.deleted", new MessageResponse("Label deleted"));
    }

    /**
     * 更新标签排序。
     */
    @PutMapping("/sort-order")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<List<LabelDefinitionResponse>> updateSortOrder(@Valid @RequestBody LabelSortOrderUpdateRequest request,
                                                                      @AuthenticationPrincipal PlatformPrincipal principal,
                                                                      HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                labelAdminAppService.updateSortOrder(request, principal.userId(), AuditRequestContext.from(httpRequest)));
    }
}
