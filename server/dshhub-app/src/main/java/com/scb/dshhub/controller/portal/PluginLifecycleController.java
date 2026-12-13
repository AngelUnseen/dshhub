package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginConfirmPublishRequest;
import com.scb.dshhub.dto.LifecycleMutationResponse;
import com.scb.dshhub.dto.PluginSubmitReviewRequest;
import com.scb.dshhub.dto.PluginVersionRereleaseRequest;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginGovernanceWorkFlowAppService;
import com.scb.dshhub.service.plugin.PluginPublishRetryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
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
    private final PluginPublishRetryService publishRetryService;
    private final com.scb.dshhub.service.plugin.PluginBuildRetryService buildRetryService;

    public PluginLifecycleController(PluginGovernanceWorkFlowAppService pluginGovernanceWorkFlowAppService,
                                     PluginPublishRetryService publishRetryService,
                                     com.scb.dshhub.service.plugin.PluginBuildRetryService buildRetryService,
                                     ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginGovernanceWorkFlowAppService = pluginGovernanceWorkFlowAppService;
        this.publishRetryService = publishRetryService;
        this.buildRetryService = buildRetryService;
    }

    /**
     * 归档插件。
     */
    @PostMapping("/{namespace}/{slug}/entries")
    public ApiResponse<LifecycleMutationResponse> archivePlugin(@PathVariable String namespace,
                                                                      @PathVariable String slug,
                                                                      @RequestBody(required = false) AdminPluginActionRequest request,
                                                                      @RequestAttribute("userId") String userId,
                                                                      @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                      HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.archivePlugin(
                        namespace,
                        slug,
                        request,
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 取消插件归档。
     */
    @PostMapping("/{namespace}/{slug}/unarchive")
    public ApiResponse<LifecycleMutationResponse> unarchivePlugin(@PathVariable String namespace,
                                                                        @PathVariable String slug,
                                                                        @RequestAttribute("userId") String userId,
                                                                        @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                        HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.unarchivePlugin(
                        namespace,
                        slug,
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 删除插件版本。
     */
    @DeleteMapping("/{namespace}/{slug}/versions/{version}")
    public ApiResponse<LifecycleMutationResponse> deleteVersion(@PathVariable String namespace,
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
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 撤下插件版本。
     */
    @PostMapping("/{namespace}/{slug}/versions/{version}/yank")
    public ApiResponse<LifecycleMutationResponse> yankVersion(@PathVariable String namespace,
                                                                   @PathVariable String slug,
                                                                   @PathVariable String version,
                                                                   @RequestBody(required = false) AdminPluginActionRequest request,
                                                                   @RequestAttribute("userId") String userId,
                                                                   @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                   HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.yankVersion(
                        namespace,
                        slug,
                        version,
                        request,
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 撤回审核申请。
     */
    @PostMapping("/{namespace}/{slug}/versions/{version}/withdraw-review")
    public ApiResponse<LifecycleMutationResponse> withdrawReview(@PathVariable String namespace,
                                                                      @PathVariable String slug,
                                                                      @PathVariable String version,
                                                                      @RequestAttribute("userId") String userId,
                                                                      HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.withdrawReview(
                        namespace,
                        slug,
                        version,
                        userId,
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 重新发布版本。
     */
    @PostMapping("/{namespace}/{slug}/versions/{version}/rerelease")
    public ApiResponse<LifecycleMutationResponse> rereleaseVersion(@PathVariable String namespace,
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
                        request,
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 提交版本审核。
     */
    @PostMapping("/{namespace}/{slug}/submit-review")
    public ApiResponse<LifecycleMutationResponse> submitForReview(@PathVariable String namespace,
                                                                       @PathVariable String slug,
                                                                       @Valid @RequestBody PluginSubmitReviewRequest request,
                                                                       @RequestAttribute("userId") String userId,
                                                                       @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                       @AuthenticationPrincipal PlatformPrincipal principal,
                                                                       HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.submitForReview(
                        namespace,
                        slug,
                        request.version(),
                        request.targetVisibility(),
                        userId,
                        userNsRoles,
                        principal == null ? java.util.Set.of() : principal.platformRoles(),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 确认版本发布。
     */
    @PostMapping("/{namespace}/{slug}/confirm-publish")
    public ApiResponse<LifecycleMutationResponse> confirmPublish(@PathVariable String namespace,
                                                                      @PathVariable String slug,
                                                                      @Valid @RequestBody PluginConfirmPublishRequest request,
                                                                      @RequestAttribute("userId") String userId,
                                                                      @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                      @AuthenticationPrincipal PlatformPrincipal principal,
                                                                      HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginGovernanceWorkFlowAppService.confirmPublish(
                        namespace,
                        slug,
                        request.version(),
                        userId,
                        userNsRoles,
                        principal == null ? java.util.Set.of() : principal.platformRoles(),
                        principal == null ? null : principal.tokenCapabilities(),
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 重试一次失败的上架代发。
     *
     * <p>从 {@code PluginPublishController} 迁来并改名：旧形态是
     * {@code POST .../versions/{v}/publish} + {@code {"action":"RETRY"}}，
     * 路径读起来像「发布一个新版本」，实际只是把失败的那个版本再代发一次。
     * 语义归位到生命周期侧，与归档/撤下/重发并列，动词也改成 {@code retry}。
     *
     * <p>不带请求体：重试没有参数，动作本身就是参数。
     */
    @PostMapping("/{namespace}/{slug}/versions/{version}/retry")
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<Void> retryPublish(@PathVariable String namespace,
                                          @PathVariable String slug,
                                          @PathVariable String version,
                                          @AuthenticationPrincipal PlatformPrincipal principal,
                                          @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                          HttpServletRequest httpRequest) {
        requiredLogin(principal);
        String userId = principal.userId();
        publishRetryService.retryPublish(namespace, slug, version, userId, userNsRoles,
                principal.platformRoles(), AuditRequestContext.from(httpRequest));
        return ok("response.success.updated", null);
    }

    /**
     * 重试一次失败的服务端构建。
     *
     * <p>与 {@code /retry}（重试代发）并列但语义不同：那个重发已有产物，这个重跑构建。
     * 放在生命周期侧是因为它由「生命周期管理」卡片里的失败态触发，与归档/撤下同处一栏。
     *
     * <p>不带请求体：重试没有参数，动作本身就是参数。
     */
    @PostMapping("/{namespace}/{slug}/versions/{version}/build/retry")
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<Void> retryBuild(@PathVariable String namespace,
                                        @PathVariable String slug,
                                        @PathVariable String version,
                                        @AuthenticationPrincipal PlatformPrincipal principal,
                                        @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                        HttpServletRequest httpRequest) {
        requiredLogin(principal);
        buildRetryService.retryBuild(namespace, slug, version, principal.userId(), userNsRoles,
                principal.platformRoles(), AuditRequestContext.from(httpRequest));
        return ok("response.success.updated", null);
    }

}
