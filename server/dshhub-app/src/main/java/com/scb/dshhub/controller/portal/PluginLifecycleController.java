package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginGovernanceService;
import com.scb.dshhub.service.plugin.PluginGovernanceService.Actor;
import com.scb.dshhub.service.plugin.PluginGovernanceService.PluginGovernableVersion;
import com.scb.dshhub.service.plugin.PluginGovernanceService.LifecycleAction;
import com.scb.dshhub.service.plugin.PluginGovernanceService.PluginGovernanceResult;
import com.scb.dshhub.service.plugin.PluginGovernanceService.VersionAction;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件生命周期治理控制器。
 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginLifecycleController extends BaseApiController {
    private final PluginGovernanceService pluginGovernanceService;

    /**
     * 创建插件生命周期治理控制器。
     */
    public PluginLifecycleController(PluginGovernanceService pluginGovernanceService, ApiResponseFactory apiResponseFactory) {
        super(apiResponseFactory);
        this.pluginGovernanceService = pluginGovernanceService;
    }

    /**
     * 变更插件生命周期状态。
     */
    @PostMapping("/{namespace}/{slug}/lifecycle")
    @Operation(operationId = "changePluginLifecycle")
    public ApiResponse<PluginGovernanceResult> lifecycle(@PathVariable String namespace, @PathVariable String slug,
            @Valid @RequestBody PluginLifecycleRequest body, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        return ok("response.success.updated", pluginGovernanceService.lifecycle(namespace, slug, body.action(),
                body.reasonCode(), actor(principal, roles), AuditRequestContext.from(request)));
    }

    /**
     * 变更版本撤回状态。
     */
    @PostMapping("/{namespace}/{slug}/versions/{version}/yank")
    @RateLimit(category = "plugin-lifecycle", authenticated = 20, anonymous = 0, windowSeconds = 3600)
    @Operation(operationId = "changePluginVersionYank")
    public ApiResponse<PluginGovernanceResult> yank(@PathVariable String namespace, @PathVariable String slug,
            @PathVariable String version, @Valid @RequestBody PluginVersionYankRequest body,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        return ok("response.success.updated", pluginGovernanceService.changeVersion(namespace, slug, version,
                body.action(), body.reasonCode().name(), actor(principal, roles), AuditRequestContext.from(request)));
    }

    /**
     * 列出可治理的插件版本。
     */
    @GetMapping("/{namespace}/{slug}/governance/versions")
    @Operation(operationId = "listGovernablePluginVersions")
    public ApiResponse<List<PluginGovernableVersion>> versions(@PathVariable String namespace, @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        return ok("response.success.read", pluginGovernanceService.governableVersions(namespace, slug,
                actor(principal, roles)));
    }

    /**
     * 归档插件：禁止新版本与分发，元数据保留，包名继续占用。
     */
    @PostMapping("/{namespace}/{slug}/archive")
    @RateLimit(category = "plugin-lifecycle", authenticated = 20, anonymous = 0, windowSeconds = 3600)
    @Operation(operationId = "archivePlugin")
    public ApiResponse<PluginGovernanceResult> archive(@PathVariable String namespace, @PathVariable String slug,
            @Valid @RequestBody PluginGovernanceReasonRequest body, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        return ok("response.success.updated", pluginGovernanceService.archive(namespace, slug, body.reason(),
                actor(principal, roles), AuditRequestContext.from(request)));
    }

    /**
     * 取消归档：回到在用，但不自动解除隐藏。
     */
    @PostMapping("/{namespace}/{slug}/unarchive")
    @RateLimit(category = "plugin-lifecycle", authenticated = 20, anonymous = 0, windowSeconds = 3600)
    @Operation(operationId = "unarchivePlugin")
    public ApiResponse<PluginGovernanceResult> unarchive(@PathVariable String namespace, @PathVariable String slug,
            @Valid @RequestBody PluginGovernanceReasonRequest body, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        return ok("response.success.updated", pluginGovernanceService.unarchive(namespace, slug, body.reason(),
                actor(principal, roles), AuditRequestContext.from(request)));
    }

    /**
     * 构建插件治理操作者身份。
     */
    private static Actor actor(PlatformPrincipal principal, Map<Long, NamespaceRole> roles) {
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated");
        }
        var identity = PluginActorProjections.actor(principal, roles);
        return new Actor(identity, identity.superAdmin()
                || PluginActorProjections.platformRoles(principal).contains("SKILL_ADMIN"));
    }

    public enum VersionReason { QUALITY, SECURITY, MAINTENANCE, OTHER }
    public record PluginLifecycleRequest(@NotNull LifecycleAction action, @Size(max = 64) String reasonCode) {}
    public record PluginVersionYankRequest(@NotNull VersionAction action, @NotNull VersionReason reasonCode) {}
    public record PluginGovernanceReasonRequest(@NotBlank @Size(min = 4, max = 1000) String reason) {}
}
