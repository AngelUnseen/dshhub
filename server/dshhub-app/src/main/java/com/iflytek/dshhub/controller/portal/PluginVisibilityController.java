package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.plugin.PluginVisibilityAppService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件可见性管理控制器。
 */
@RestController
public class PluginVisibilityController {
    private final PluginVisibilityAppService visibility;
    private final ApiResponseFactory responses;

    /**
     * 创建插件可见性管理控制器。
     */
    public PluginVisibilityController(PluginVisibilityAppService visibility, ApiResponseFactory responses) {
        this.visibility = visibility;
        this.responses = responses;
    }

    /**
     * 收窄插件可见范围。
     */
    @PatchMapping("/api/v1/plugins/{namespace}/{slug}/visibility")
    @Operation(operationId = "narrowPluginVisibility")
    public ApiResponse<VisibilityResponse> narrow(@PathVariable String namespace, @PathVariable String slug,
                       @Valid @RequestBody VisibilityRequest body,
                       @AuthenticationPrincipal PlatformPrincipal principal,
                       @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
                       HttpServletRequest request) {
        PluginVisibility requested = parse(body.visibility());
        visibility.narrow(namespace, slug, requested, body.reasonCode(),
                PluginActorProjections.actor(principal, roles), AuditRequestContext.from(request));
        return responses.ok("response.success", new VisibilityResponse(requested));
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
        throw new PluginApiException("PLUGIN_VALIDATION_VISIBILITY_INVALID", "plugin.error.visibilityInvalid");
    }

    public record VisibilityResponse(PluginVisibility visibility) {}

    public record VisibilityRequest(
            @Schema(implementation = PluginVisibility.class, requiredMode = Schema.RequiredMode.REQUIRED) String visibility,
            @Size(max = 64) String reasonCode) {}
}
