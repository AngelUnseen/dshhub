package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginConfirmPublishRequest;
import com.scb.dshhub.dto.PluginLifecycleMutationResponse;
import com.scb.dshhub.dto.PluginSubmitReviewRequest;
import com.scb.dshhub.dto.PluginVersionRereleaseRequest;
import com.scb.dshhub.dto.PluginVersionYankRequest;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginGovernanceService;
import com.scb.dshhub.service.plugin.PluginGovernanceService.Actor;
import com.scb.dshhub.service.plugin.PluginGovernanceService.PluginGovernableVersion;
import com.scb.dshhub.service.plugin.PluginGovernanceService.PluginGovernanceResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件生命周期管理控制器。
 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginLifecycleController extends BaseApiController {

    private final PluginGovernanceService pluginGovernanceService;

    /**
     * 创建插件生命周期管理控制器。
     */
    public PluginLifecycleController(PluginGovernanceService pluginGovernanceService,
                                     ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginGovernanceService = pluginGovernanceService;
    }

    /**
     * 归档插件。
     */
    @PostMapping("/{namespace}/{slug}/archive")
    public ApiResponse<PluginGovernanceResult> archivePlugin(@PathVariable String namespace,
                                                             @PathVariable String slug,
                                                             @RequestBody(required = false) AdminPluginActionRequest request,
                                                             @AuthenticationPrincipal PlatformPrincipal principal,
                                                             @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                             HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceService.archive(
                        namespace,
                        slug,
                        request == null ? null : request.reason(),
                        actor(principal, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 取消插件归档。
     */
    @PostMapping("/{namespace}/{slug}/unarchive")
    public ApiResponse<PluginGovernanceResult> unarchivePlugin(@PathVariable String namespace,
                                                               @PathVariable String slug,
                                                               @RequestBody(required = false) AdminPluginActionRequest request,
                                                               @AuthenticationPrincipal PlatformPrincipal principal,
                                                               @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                               HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceService.unarchive(
                        namespace,
                        slug,
                        request == null ? null : request.reason(),
                        actor(principal, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 删除插件版本。
     */
    @DeleteMapping("/{namespace}/{slug}/versions/{version}")
    public ApiResponse<PluginLifecycleMutationResponse> deleteVersion(@PathVariable String namespace,
                                                                     @PathVariable String slug,
                                                                     @PathVariable String version,
                                                                     @AuthenticationPrincipal PlatformPrincipal principal,
                                                                     @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                     HttpServletRequest httpRequest) {
        return ok("response.success.deleted",
                pluginGovernanceService.deleteVersion(
                        namespace,
                        slug,
                        version,
                        actor(principal, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 撤回插件版本。
     */
    @PostMapping("/{namespace}/{slug}/versions/{version}/yank")
    public ApiResponse<PluginGovernanceResult> yankVersion(@PathVariable String namespace,
                                                          @PathVariable String slug,
                                                          @PathVariable String version,
                                                          @RequestBody(required = false) PluginVersionYankRequest request,
                                                          @AuthenticationPrincipal PlatformPrincipal principal,
                                                          @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                          HttpServletRequest httpRequest) {
        Actor actor = actor(principal, userNsRoles);
        AuditRequestContext auditContext = AuditRequestContext.from(httpRequest);
        String reason = request == null ? null : request.reason();
        PluginGovernanceResult result = request != null && request.unyankRequested()
                ? pluginGovernanceService.unyankVersion(namespace, slug, version, reason, actor, auditContext)
                : pluginGovernanceService.yankVersion(namespace, slug, version, reason, actor, auditContext);
        return ok("response.success.updated", result);
    }

    /**
     * 撤回审核申请。
     */
    @PostMapping("/{namespace}/{slug}/versions/{version}/withdraw-review")
    public ApiResponse<PluginLifecycleMutationResponse> withdrawReview(@PathVariable String namespace,
                                                                      @PathVariable String slug,
                                                                      @PathVariable String version,
                                                                      @AuthenticationPrincipal PlatformPrincipal principal,
                                                                      @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                      HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceService.withdrawReview(
                        namespace,
                        slug,
                        version,
                        actor(principal, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 重新发布版本。
     */
    @PostMapping("/{namespace}/{slug}/versions/{version}/rerelease")
    public ApiResponse<PluginLifecycleMutationResponse> rereleaseVersion(@PathVariable String namespace,
                                                                        @PathVariable String slug,
                                                                        @PathVariable String version,
                                                                        @Valid @RequestBody PluginVersionRereleaseRequest request,
                                                                        @AuthenticationPrincipal PlatformPrincipal principal,
                                                                        @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                        HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceService.rereleaseVersion(
                        namespace,
                        slug,
                        version,
                        request.targetVersion(),
                        actor(principal, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 提交版本审核。
     */
    @PostMapping("/{namespace}/{slug}/submit-review")
    public ApiResponse<PluginLifecycleMutationResponse> submitForReview(@PathVariable String namespace,
                                                                       @PathVariable String slug,
                                                                       @Valid @RequestBody PluginSubmitReviewRequest request,
                                                                       @AuthenticationPrincipal PlatformPrincipal principal,
                                                                       @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                       HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceService.submitForReview(
                        namespace,
                        slug,
                        request.version(),
                        actor(principal, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 确认版本发布。
     */
    @PostMapping("/{namespace}/{slug}/confirm-publish")
    public ApiResponse<PluginLifecycleMutationResponse> confirmPublish(@PathVariable String namespace,
                                                                      @PathVariable String slug,
                                                                      @Valid @RequestBody PluginConfirmPublishRequest request,
                                                                      @AuthenticationPrincipal PlatformPrincipal principal,
                                                                      @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                      HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceService.confirmPublish(
                        namespace,
                        slug,
                        request.version(),
                        actor(principal, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 列出可治理的插件版本。
     */
    @GetMapping("/{namespace}/{slug}/governance/versions")
    public ApiResponse<List<PluginGovernableVersion>> versions(@PathVariable String namespace,
                                                              @PathVariable String slug,
                                                              @AuthenticationPrincipal PlatformPrincipal principal,
                                                              @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok("response.success.read",
                pluginGovernanceService.governableVersions(
                        namespace,
                        slug,
                        actor(principal, userNsRoles)));
    }

    /**
     * 构建插件治理操作者身份。
     */
    private static Actor actor(PlatformPrincipal principal, Map<Long, NamespaceRole> userNsRoles) {
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated");
        }
        return new Actor(PluginActorProjections.actor(principal, userNsRoles));
    }
}
