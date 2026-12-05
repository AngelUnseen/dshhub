package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginDeleteResponse;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginDeleteAppService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 门户插件删除控制器。
 */
@RestController
@RequestMapping("/api/web/plugins")
public class PluginLifecycleDeleteController extends BaseApiController {

    private final PluginDeleteAppService pluginDeleteAppService;

    /**
     * 创建门户插件删除控制器。
     */
    public PluginLifecycleDeleteController(PluginDeleteAppService pluginDeleteAppService,
                                           ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginDeleteAppService = pluginDeleteAppService;
    }

    /**
     * 按标识删除插件。
     */
    @DeleteMapping("/id/{pluginId}")
    public ApiResponse<PluginDeleteResponse> deletePluginById(@PathVariable Long pluginId,
                                                              @AuthenticationPrincipal PlatformPrincipal principal,
                                                              HttpServletRequest httpRequest) {
        PluginDeleteAppService.DeleteResult result = pluginDeleteAppService.deletePluginByIdFromPortal(
                pluginId,
                principal.userId(),
                principal.platformRoles(),
                AuditRequestContext.from(httpRequest)
        );
        return ok("response.success.deleted", new PluginDeleteResponse(
                result.pluginId(),
                result.namespace(),
                result.slug(),
                result.deleted()
        ));
    }

    /**
     * 按命名空间和名称删除插件。
     */
    @DeleteMapping("/{namespace}/{slug}")
    public ApiResponse<PluginDeleteResponse> deletePlugin(@PathVariable String namespace,
                                                          @PathVariable String slug,
                                                          @AuthenticationPrincipal PlatformPrincipal principal,
                                                          HttpServletRequest httpRequest) {
        PluginDeleteAppService.DeleteResult result = pluginDeleteAppService.deletePluginFromPortal(
                namespace,
                slug,
                principal.userId(),
                principal.platformRoles(),
                AuditRequestContext.from(httpRequest)
        );
        return ok("response.success.deleted", new PluginDeleteResponse(
                result.pluginId(),
                result.namespace(),
                result.slug(),
                result.deleted()
        ));
    }
}
