package com.scb.dshhub.controller.portal;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;


import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginVisibilityAppService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 插件可见性管理控制器。
 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginVisibilityController extends BaseApiController {
    private final PluginVisibilityAppService visibility;
    private final ApiResponseFactory responses;

    /**
     * 创建插件可见性管理控制器。
     */
    public PluginVisibilityController(PluginVisibilityAppService visibility, ApiResponseFactory responses,
                                      ApiResponseFactory apiResponseFactory) {
        super(apiResponseFactory);
        this.visibility = visibility;
        this.responses = responses;
    }

    /**
     * 调整插件可见范围：收窄直接生效，扩大创建审核申请。
     */
    @PatchMapping("/{namespace}/{slug}/visibility")
    @Operation(operationId = "changePluginVisibility")
    public ApiResponse<PluginVisibilityAppService.VisibilityResponse> change(@PathVariable String namespace, @PathVariable String slug,
                       @Valid @RequestBody VisibilityRequest body,
                       @RequestAttribute(value = "userId", required = false) String userId,
                       @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
                       @AuthenticationPrincipal PlatformPrincipal principal,
                       HttpServletRequest request) {
        Map<Long, NamespaceRole> namespaceRoles = roles != null ? roles : Map.of();
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();
        PluginVisibility requested = parse(body.visibility());
        var result = visibility.change(namespace, slug, requested, body.reasonCode(),
                userId, namespaceRoles, platformRoles, AuditRequestContext.from(request));
        return responses.ok("response.success", result);
    }

    /**
     * 解析插件可见性。
     */
    private static PluginVisibility parse(String value) {
        if (value != null) {
            try {
                return PluginVisibility.valueOf(value);
            } catch (IllegalArgumentException ignored) {
            }
        }
        throw new DomainBadRequestException("plugin.error.visibilityInvalid", "PLUGIN_VALIDATION_VISIBILITY_INVALID", Map.of());
    }

    @GetMapping("/{namespace}/{slug}/visibility")
    public ApiResponse<PluginVisibilityAppService.VisibilityResponse> state(@PathVariable String namespace, @PathVariable String slug,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        Map<Long, NamespaceRole> namespaceRoles = roles != null ? roles : Map.of();
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();
        return responses.ok("response.success",
                visibility.state(namespace, slug, userId, namespaceRoles, platformRoles));
    }

    @PostMapping("/{namespace}/{slug}/visibility/withdraw")
    public ApiResponse<PluginVisibilityAppService.VisibilityResponse> withdraw(@PathVariable String namespace, @PathVariable String slug,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal, HttpServletRequest request) {
        Map<Long, NamespaceRole> namespaceRoles = roles != null ? roles : Map.of();
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();
        return responses.ok("response.success",
                visibility.withdraw(namespace, slug, userId, namespaceRoles, platformRoles,
                        AuditRequestContext.from(request)));
    }

    public record VisibilityRequest(
            @Schema(implementation = PluginVisibility.class, requiredMode = Schema.RequiredMode.REQUIRED) String visibility,
            @Size(max = 64) String reasonCode) {}
}
