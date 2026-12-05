package com.scb.dshhub.controller.admin;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.dto.AdminPluginOwnerTransferRequest;
import com.scb.dshhub.dto.AdminPluginOwnerTransferResponse;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginGovernanceWorkFlowAppService;
import com.scb.dshhub.service.plugin.PluginGovernanceWorkFlowAppService.Actor;
import com.scb.dshhub.service.plugin.PluginGovernanceWorkFlowAppService.PluginGovernanceResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Set;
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

    private final PluginGovernanceWorkFlowAppService pluginGovernanceWorkFlowAppService;

    /**
     * 创建平台插件治理控制器。
     */
    public AdminPluginController(ApiResponseFactory responseFactory,
                                 PluginGovernanceWorkFlowAppService pluginGovernanceWorkFlowAppService) {
        super(responseFactory);
        this.pluginGovernanceWorkFlowAppService = pluginGovernanceWorkFlowAppService;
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
                pluginGovernanceWorkFlowAppService.hide(
                        namespace,
                        slug,
                        request == null ? null : request.reason(),
                        platformActor(principal),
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
                pluginGovernanceWorkFlowAppService.unhide(
                        namespace,
                        slug,
                        platformActor(principal),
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
        pluginGovernanceWorkFlowAppService.transferOwner(namespace, slug, request.ownerId(), platformActor(principal),
                AuditRequestContext.from(httpRequest));
        return ok("response.success.updated",
                new AdminPluginOwnerTransferResponse(namespace, slug, request.ownerId().trim()));
    }

    /**
     * 平台入口的调用方投影：这些端点已由 {@code @PreAuthorize} 限定为平台管理员，
     * 因此按 SUPER_ADMIN 投影构建，不需要命名空间角色。
     */
    private static Actor platformActor(PlatformPrincipal principal) {
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated");
        }
        return new Actor(PluginVisibilityActor.of(principal.userId(), Set.of(), true));
    }
}
