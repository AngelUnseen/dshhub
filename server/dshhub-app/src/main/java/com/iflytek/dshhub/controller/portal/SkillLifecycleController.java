package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.dto.AdminSkillActionRequest;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.ConfirmPublishRequest;
import com.iflytek.dshhub.dto.SkillLifecycleMutationResponse;
import com.iflytek.dshhub.dto.SkillVersionRereleaseRequest;
import com.iflytek.dshhub.dto.SubmitReviewRequest;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.GovernanceWorkflowAppService;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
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
 * 技能生命周期管理控制器。
 */
@RestController
@RequestMapping({"/api/v1/skills", "/api/web/skills"})
public class SkillLifecycleController extends BaseApiController {

    private final GovernanceWorkflowAppService governanceWorkflowAppService;

    /**
     * 创建技能生命周期管理控制器。
     */
    public SkillLifecycleController(GovernanceWorkflowAppService governanceWorkflowAppService,
                                    ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.governanceWorkflowAppService = governanceWorkflowAppService;
    }

    /**
     * 归档技能。
     */
    @PostMapping("/{namespace}/{slug}/archive")
    public ApiResponse<SkillLifecycleMutationResponse> archiveSkill(@PathVariable String namespace,
                                                                    @PathVariable String slug,
                                                                    @RequestBody(required = false) AdminSkillActionRequest request,
                                                                    @RequestAttribute("userId") String userId,
                                                                    @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                    HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                governanceWorkflowAppService.archiveSkill(
                        namespace,
                        slug,
                        request,
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 取消技能归档。
     */
    @PostMapping("/{namespace}/{slug}/unarchive")
    public ApiResponse<SkillLifecycleMutationResponse> unarchiveSkill(@PathVariable String namespace,
                                                                      @PathVariable String slug,
                                                                      @RequestAttribute("userId") String userId,
                                                                      @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                      HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                governanceWorkflowAppService.unarchiveSkill(
                        namespace,
                        slug,
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 删除技能版本。
     */
    @DeleteMapping("/{namespace}/{slug}/versions/{version}")
    public ApiResponse<SkillLifecycleMutationResponse> deleteVersion(@PathVariable String namespace,
                                                                     @PathVariable String slug,
                                                                     @PathVariable String version,
                                                                     @RequestAttribute("userId") String userId,
                                                                     @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                     HttpServletRequest httpRequest) {
        return ok("response.success.deleted",
                governanceWorkflowAppService.deleteVersion(
                        namespace,
                        slug,
                        version,
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 撤回技能版本。
     */
    @PostMapping("/{namespace}/{slug}/versions/{version}/yank")
    public ApiResponse<SkillLifecycleMutationResponse> yankVersion(@PathVariable String namespace,
                                                                  @PathVariable String slug,
                                                                  @PathVariable String version,
                                                                  @RequestBody(required = false) AdminSkillActionRequest request,
                                                                  @RequestAttribute("userId") String userId,
                                                                  @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                  HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                governanceWorkflowAppService.yankVersion(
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
    public ApiResponse<SkillLifecycleMutationResponse> withdrawReview(@PathVariable String namespace,
                                                                     @PathVariable String slug,
                                                                     @PathVariable String version,
                                                                     @RequestAttribute("userId") String userId,
                                                                     HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                governanceWorkflowAppService.withdrawReviewVersion(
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
    public ApiResponse<SkillLifecycleMutationResponse> rereleaseVersion(@PathVariable String namespace,
                                                                        @PathVariable String slug,
                                                                        @PathVariable String version,
                                                                        @Valid @RequestBody SkillVersionRereleaseRequest request,
                                                                        @RequestAttribute("userId") String userId,
                                                                        @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                        @AuthenticationPrincipal PlatformPrincipal principal,
                                                                        HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                governanceWorkflowAppService.rereleaseVersion(
                        namespace,
                        slug,
                        version,
                        request,
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest), principal == null ? null : principal.tokenCapabilities()));
    }

    /**
     * 提交版本审核。
     */
    @PostMapping("/{namespace}/{slug}/submit-review")
    public ApiResponse<SkillLifecycleMutationResponse> submitForReview(@PathVariable String namespace,
                                                                        @PathVariable String slug,
                                                                        @Valid @RequestBody SubmitReviewRequest request,
                                                                        @RequestAttribute("userId") String userId,
                                                                        @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                        HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                governanceWorkflowAppService.submitForReview(
                        namespace,
                        slug,
                        request.version(),
                        request.targetVisibility(),
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest)));
    }

    /**
     * 确认版本发布。
     */
    @PostMapping("/{namespace}/{slug}/confirm-publish")
    public ApiResponse<SkillLifecycleMutationResponse> confirmPublish(@PathVariable String namespace,
                                                                       @PathVariable String slug,
                                                                       @Valid @RequestBody ConfirmPublishRequest request,
                                                                       @RequestAttribute("userId") String userId,
                                                                       @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                                       @AuthenticationPrincipal PlatformPrincipal principal,
                                                                       HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                governanceWorkflowAppService.confirmPublish(
                        namespace,
                        slug,
                        request.version(),
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest), principal.tokenCapabilities()));
    }
}
