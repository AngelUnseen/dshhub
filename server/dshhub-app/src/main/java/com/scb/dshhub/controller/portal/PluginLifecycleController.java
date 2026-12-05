package com.scb.dshhub.controller.portal;

import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginConfirmPublishRequest;
import com.scb.dshhub.dto.PluginLifecycleMutationResponse;
import com.scb.dshhub.dto.PluginSubmitReviewRequest;
import com.scb.dshhub.dto.PluginVersionRereleaseRequest;
import com.scb.dshhub.dto.PluginVersionYankRequest;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginGovernanceWorkFlowAppService;
import com.scb.dshhub.service.plugin.PluginGovernanceWorkFlowAppService.Actor;
import com.scb.dshhub.service.plugin.PluginGovernanceWorkFlowAppService.PluginGovernableVersion;
import com.scb.dshhub.service.plugin.PluginGovernanceWorkFlowAppService.PluginGovernanceResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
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

    private final PluginGovernanceWorkFlowAppService pluginGovernanceWorkFlowAppService;

    public PluginLifecycleController(PluginGovernanceWorkFlowAppService pluginGovernanceWorkFlowAppService,
                                     ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginGovernanceWorkFlowAppService = pluginGovernanceWorkFlowAppService;
    }

    /**
     * 归档插件。
     */
    @PostMapping("/{namespace}/{slug}/archive")
    public ApiResponse<PluginGovernanceResult> archivePlugin(@PathVariable String namespace,
                                                             @PathVariable String slug,
                                                             @RequestBody(required = false) AdminPluginActionRequest request,
                                                             @RequestAttribute("userId") String userId,
                                                             @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                             HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.archive(
                        namespace,
                        slug,
                        request == null ? null : request.reason(),
                        actor(userId, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 取消插件归档。
     */
    @PostMapping("/{namespace}/{slug}/unarchive")
    public ApiResponse<PluginGovernanceResult> unarchivePlugin(@PathVariable String namespace,
                                                               @PathVariable String slug,
                                                               @RequestBody(required = false) AdminPluginActionRequest request,
                                                               @RequestAttribute("userId") String userId,
                                                               @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                               HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.unarchive(
                        namespace,
                        slug,
                        request == null ? null : request.reason(),
                        actor(userId, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 删除插件版本。
     */
    @DeleteMapping("/{namespace}/{slug}/versions/{version}")
    public ApiResponse<PluginLifecycleMutationResponse> deleteVersion(@PathVariable String namespace,
                                                                     @PathVariable String slug,
                                                                     @PathVariable String version,
                                                                     @RequestAttribute("userId") String userId,
                                                                     @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                     HttpServletRequest httpRequest) {
        return ok("response.success.deleted",
                pluginGovernanceWorkFlowAppService.deleteVersion(
                        namespace,
                        slug,
                        version,
                        actor(userId, userNsRoles),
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
                                                          @RequestAttribute("userId") String userId,
                                                          @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                          HttpServletRequest httpRequest) {
        Actor actor = actor(userId, userNsRoles);
        AuditRequestContext auditContext = AuditRequestContext.from(httpRequest);
        String reason = request == null ? null : request.reason();
        PluginGovernanceResult result = request != null && request.unyankRequested()
                ? pluginGovernanceWorkFlowAppService.unyankVersion(namespace, slug, version, reason, actor, auditContext)
                : pluginGovernanceWorkFlowAppService.yankVersion(namespace, slug, version, reason, actor, auditContext);
        return ok("response.success.updated", result);
    }

    /**
     * 撤回审核申请。
     */
    @PostMapping("/{namespace}/{slug}/versions/{version}/withdraw-review")
    public ApiResponse<PluginLifecycleMutationResponse> withdrawReview(@PathVariable String namespace,
                                                                      @PathVariable String slug,
                                                                      @PathVariable String version,
                                                                      @RequestAttribute("userId") String userId,
                                                                      HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.withdrawReview(
                        namespace,
                        slug,
                        version,
                        actor(userId, null),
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
                                                                        @RequestAttribute("userId") String userId,
                                                                        @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                        HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.rereleaseVersion(
                        namespace,
                        slug,
                        version,
                        request.targetVersion(),
                        actor(userId, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 提交版本审核。
     */
    @PostMapping("/{namespace}/{slug}/submit-review")
    public ApiResponse<PluginLifecycleMutationResponse> submitForReview(@PathVariable String namespace,
                                                                       @PathVariable String slug,
                                                                       @Valid @RequestBody PluginSubmitReviewRequest request,
                                                                       @RequestAttribute("userId") String userId,
                                                                       @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                       HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.submitForReview(
                        namespace,
                        slug,
                        request.version(),
                        actor(userId, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 确认版本发布。
     */
    @PostMapping("/{namespace}/{slug}/confirm-publish")
    public ApiResponse<PluginLifecycleMutationResponse> confirmPublish(@PathVariable String namespace,
                                                                      @PathVariable String slug,
                                                                      @Valid @RequestBody PluginConfirmPublishRequest request,
                                                                      @RequestAttribute("userId") String userId,
                                                                      @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                      HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.confirmPublish(
                        namespace,
                        slug,
                        request.version(),
                        actor(userId, userNsRoles),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 列出可治理的插件版本。
     */
    @GetMapping("/{namespace}/{slug}/governance/versions")
    public ApiResponse<List<PluginGovernableVersion>> versions(@PathVariable String namespace,
                                                              @PathVariable String slug,
                                                              @RequestAttribute("userId") String userId,
                                                              @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok("response.success.read",
                pluginGovernanceWorkFlowAppService.governableVersions(
                        namespace,
                        slug,
                        actor(userId, userNsRoles)));
    }

    /**
     * 构建插件治理操作者身份。
     */
    private static Actor actor(String userId, Map<Long, NamespaceRole> userNsRoles) {
        return new Actor(userId == null || userId.isBlank()
                ? PluginVisibilityActor.anonymous()
                : PluginVisibilityActor.of(userId, userNsRoles, false));
    }
}
