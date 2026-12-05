package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginDeleteResponse;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginDeleteAppService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件彻底删除控制器。
 */
@RestController
@RequestMapping("/api/v1/plugins")
public class PluginDeleteController extends BaseApiController {

    private final PluginDeleteAppService pluginDeleteAppService;

    /**
     * 创建插件彻底删除控制器。
     */
    public PluginDeleteController(PluginDeleteAppService pluginDeleteAppService,
                                  ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginDeleteAppService = pluginDeleteAppService;
    }

    /**
     * 按标识彻底删除插件。
     */
    @DeleteMapping("/id/{pluginId}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<PluginDeleteResponse> deletePluginById(@PathVariable Long pluginId,
                                                              @AuthenticationPrincipal PlatformPrincipal principal,
                                                              HttpServletRequest request) {
        PluginDeleteAppService.DeleteResult result = pluginDeleteAppService.deletePluginById(
                pluginId,
                principal.userId(),
                AuditRequestContext.from(request)
        );
        return ok("response.success.deleted", new PluginDeleteResponse(
                result.pluginId(),
                result.namespace(),
                result.slug(),
                result.deleted()
        ));
    }

    /**
     * 按命名空间和名称彻底删除插件。
     */
    @DeleteMapping("/{namespace}/{slug}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<PluginDeleteResponse> deletePlugin(@PathVariable String namespace,
                                                          @PathVariable String slug,
                                                          @AuthenticationPrincipal PlatformPrincipal principal,
                                                          HttpServletRequest request) {
        PluginDeleteAppService.DeleteResult result = pluginDeleteAppService.deletePlugin(
                namespace,
                slug,
                principal.userId(),
                AuditRequestContext.from(request)
        );
        return ok("response.success.deleted", new PluginDeleteResponse(
                result.pluginId(),
                result.namespace(),
                result.slug(),
                result.deleted()
        ));
    }
}
