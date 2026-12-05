package com.scb.dshhub.controller.admin;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.dto.AdminPluginOwnerTransferRequest;
import com.scb.dshhub.dto.AdminPluginOwnerTransferResponse;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginLifecycleAppService;
import com.scb.dshhub.service.plugin.PluginLifecycleAppService.PluginGovernanceResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台插件治理控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/plugins")
public class AdminPluginController extends BaseApiController {

    private final PluginLifecycleAppService pluginLifecycleAppService;

    /**
     * 创建平台插件治理控制器。
     */
    public AdminPluginController(ApiResponseFactory responseFactory,
                                 PluginLifecycleAppService pluginLifecycleAppService) {
        super(responseFactory);
        this.pluginLifecycleAppService = pluginLifecycleAppService;
    }

    /**
     * 隐藏插件。
     */
    @PostMapping("/{namespace}/{slug}/hide")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<PluginGovernanceResult> hidePlugin(@PathVariable String namespace,
                                                          @PathVariable String slug,
                                                          @RequestBody(required = false) AdminPluginActionRequest request,
                                                          @AuthenticationPrincipal PlatformPrincipal principal,
                                                          HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginLifecycleAppService.hidePlugin(
                        namespace,
                        slug,
                        request == null ? null : request.reason(),
                        principal.userId(),
                        principal.platformRoles(),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 恢复隐藏的插件。
     */
    @PostMapping("/{namespace}/{slug}/unhide")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<PluginGovernanceResult> unhidePlugin(@PathVariable String namespace,
                                                            @PathVariable String slug,
                                                            @AuthenticationPrincipal PlatformPrincipal principal,
                                                            HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginLifecycleAppService.unhidePlugin(
                        namespace,
                        slug,
                        principal.userId(),
                        principal.platformRoles(),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 转移插件归属人。
     */
    @PostMapping("/{namespace}/{slug}/owner")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<AdminPluginOwnerTransferResponse> transferOwner(@PathVariable String namespace,
                                                                       @PathVariable String slug,
                                                                       @Valid @RequestBody AdminPluginOwnerTransferRequest request,
                                                                       @AuthenticationPrincipal PlatformPrincipal principal,
                                                                       HttpServletRequest httpRequest) {
        pluginLifecycleAppService.transferOwner(namespace, slug, request.ownerId(), principal.userId(),
                principal.platformRoles(), AuditRequestContext.from(httpRequest));
        return ok("response.success.updated",
                new AdminPluginOwnerTransferResponse(namespace, slug, request.ownerId().trim()));
    }
}
