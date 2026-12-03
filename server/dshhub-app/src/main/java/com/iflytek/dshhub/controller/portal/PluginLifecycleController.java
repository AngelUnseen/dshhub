package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.ratelimit.RateLimit;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.plugin.PluginGovernanceService;
import com.iflytek.dshhub.service.plugin.PluginGovernanceService.Actor;
import com.iflytek.dshhub.service.plugin.PluginGovernanceService.BlacklistAction;
import com.iflytek.dshhub.service.plugin.PluginGovernanceService.PluginGovernableVersion;
import com.iflytek.dshhub.service.plugin.PluginGovernanceService.LifecycleAction;
import com.iflytek.dshhub.service.plugin.PluginGovernanceService.PluginNameReleaseResult;
import com.iflytek.dshhub.service.plugin.PluginGovernanceService.PluginGovernanceResult;
import com.iflytek.dshhub.service.plugin.PluginGovernanceService.VersionAction;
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
@RequestMapping("/api/v1/plugins/{namespace}/{slug}")
public class PluginLifecycleController {
    private final PluginGovernanceService governance;
    private final ApiResponseFactory responses;

    /**
     * 创建插件生命周期治理控制器。
     */
    public PluginLifecycleController(PluginGovernanceService governance, ApiResponseFactory responses) {
        this.governance = governance;
        this.responses = responses;
    }

    /**
     * 变更插件生命周期状态。
     */
    @PostMapping("/lifecycle")
    @Operation(operationId = "changePluginLifecycle")
    public ApiResponse<PluginGovernanceResult> lifecycle(@PathVariable String namespace, @PathVariable String slug,
            @Valid @RequestBody PluginLifecycleRequest body, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        return responses.ok("response.success.updated", governance.lifecycle(namespace, slug, body.action(),
                body.reasonCode(), actor(principal, roles), AuditRequestContext.from(request)));
    }

    /**
     * 变更版本撤回状态。
     */
    @PostMapping("/versions/{version}/yank")
    @RateLimit(category = "plugin-lifecycle", authenticated = 20, anonymous = 0, windowSeconds = 3600)
    @Operation(operationId = "changePluginVersionYank")
    public ApiResponse<PluginGovernanceResult> yank(@PathVariable String namespace, @PathVariable String slug,
            @PathVariable String version, @Valid @RequestBody PluginVersionYankRequest body,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        return responses.ok("response.success.updated", governance.changeVersion(namespace, slug, version,
                body.action(), body.reasonCode().name(), actor(principal, roles), AuditRequestContext.from(request)));
    }

    /**
     * 列出可治理的插件版本。
     */
    @GetMapping("/governance/versions")
    @Operation(operationId = "listGovernablePluginVersions")
    public ApiResponse<List<PluginGovernableVersion>> versions(@PathVariable String namespace, @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        return responses.ok("response.success.read", governance.governableVersions(namespace, slug,
                actor(principal, roles)));
    }

    /**
     * 移除插件。
     */
    @PostMapping("/delete")
    @RateLimit(category = "plugin-lifecycle", authenticated = 20, anonymous = 0, windowSeconds = 3600)
    @Operation(operationId = "removePlugin")
    public ApiResponse<PluginGovernanceResult> remove(@PathVariable String namespace, @PathVariable String slug,
            @Valid @RequestBody PluginGovernanceReasonRequest body, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        return responses.ok("response.success.updated", governance.remove(namespace, slug, body.reason(),
                actor(principal, roles), AuditRequestContext.from(request)));
    }

    /**
     * 释放插件名称。
     */
    @PostMapping("/release-name")
    @RateLimit(category = "plugin-lifecycle", authenticated = 20, anonymous = 0, windowSeconds = 3600)
    @Operation(operationId = "releasePluginName")
    public ApiResponse<PluginNameReleaseResult> releaseName(@PathVariable String namespace, @PathVariable String slug,
            @Valid @RequestBody PluginGovernanceReasonRequest body, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        return responses.ok("response.success.updated", governance.releaseName(namespace, slug, body.reason(),
                actor(principal, roles), AuditRequestContext.from(request)));
    }

    /**
     * 变更插件黑名单状态。
     */
    @PostMapping("/blacklist")
    @Operation(operationId = "changePluginBlacklist")
    public ApiResponse<PluginGovernanceResult> blacklist(@PathVariable String namespace, @PathVariable String slug,
            @Valid @RequestBody PluginBlacklistRequest body, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        return responses.ok("response.success.updated", governance.blacklist(namespace, slug, body.action(),
                body.reason(), actor(principal, roles), AuditRequestContext.from(request)));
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
    public record PluginBlacklistRequest(@NotNull BlacklistAction action, @NotBlank @Size(min = 4, max = 1000) String reason) {}
}
