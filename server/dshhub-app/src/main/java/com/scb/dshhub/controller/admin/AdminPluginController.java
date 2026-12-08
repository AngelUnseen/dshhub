package com.scb.dshhub.controller.admin;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.LifecycleMutationResponse;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginLifecycleAppService;
import jakarta.servlet.http.HttpServletRequest;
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
    @PostMapping("/{pluginId}/hide")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<LifecycleMutationResponse> hidePlugin(@PathVariable Long pluginId,
                                                             @RequestBody(required = false) AdminPluginActionRequest request,
                                                             @AuthenticationPrincipal PlatformPrincipal principal,
                                                             HttpServletRequest httpRequest) {
        var plugin = pluginLifecycleAppService.hidePlugin(
                pluginId,
                request != null ? request.reason() : null,
                principal.userId(),
                AuditRequestContext.from(httpRequest)
        );
        return ok("response.success.updated",
                new LifecycleMutationResponse(plugin.getId(), null, "HIDE", plugin.getStatus().name()));
    }

    /**
     * 恢复隐藏的插件。
     */
    @PostMapping("/{pluginId}/unhide")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<LifecycleMutationResponse> unhidePlugin(@PathVariable Long pluginId,
                                                               @AuthenticationPrincipal PlatformPrincipal principal,
                                                               HttpServletRequest httpRequest) {
        var plugin = pluginLifecycleAppService.unhidePlugin(
                pluginId,
                principal.userId(),
                AuditRequestContext.from(httpRequest)
        );
        return ok("response.success.updated",
                new LifecycleMutationResponse(plugin.getId(), null, "UNHIDE", plugin.getStatus().name()));
    }

    /**
     * 撤回插件版本。
     */
    @PostMapping("/versions/{versionId}/yank")
    @PreAuthorize("hasAnyRole('SKILL_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<LifecycleMutationResponse> yankVersion(@PathVariable Long versionId,
                                                              @RequestBody(required = false) AdminPluginActionRequest request,
                                                              @AuthenticationPrincipal PlatformPrincipal principal,
                                                              HttpServletRequest httpRequest) {
        var version = pluginLifecycleAppService.yankVersionById(
                versionId,
                request != null ? request.reason() : null,
                principal.userId(),
                AuditRequestContext.from(httpRequest)
        );
        return ok("response.success.updated",
                new LifecycleMutationResponse(version.getPluginId(), version.getId(), "YANK",
                        version.getStatus().name()));
    }
}
