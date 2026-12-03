package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.repository.NamespacePluginQueryRepository;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 命名空间插件查询控制器。
 */
@RestController
public class NamespacePluginController {
    private final NamespacePluginQueryRepository plugins;
    private final ApiResponseFactory responses;

    /**
     * 创建命名空间插件查询控制器。
     */
    public NamespacePluginController(NamespacePluginQueryRepository plugins, ApiResponseFactory responses) {
        this.plugins = plugins;
        this.responses = responses;
    }

    /**
     * 列出命名空间内的插件。
     */
    @GetMapping("/api/v1/dashboard/namespaces/{slug}/plugins")
    @Operation(operationId = "listNamespacePlugins")
    public ApiResponse<List<NamespacePluginQueryRepository.NamespacePluginRow>> list(
            @PathVariable String slug, @RequestParam(required = false) String label,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        return responses.ok("response.success.read", plugins.load(slug, label, PluginActorProjections.actor(principal, roles)));
    }
}
