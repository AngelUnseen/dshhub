package com.scb.dshhub.controller.admin;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.dto.AdminSkillActionRequest;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.LifecycleMutationResponse;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.SkillLifecycleAppService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台技能治理控制器。
 *
 * <p>与 {@code AdminPluginController} 同构：只做传输与响应组装，编排交给
 * {@link SkillLifecycleAppService}，审计请求上下文统一由 {@link AuditRequestContext} 聚合。
 */
@RestController
@RequestMapping("/api/v1/admin/skills")
public class AdminSkillController extends BaseApiController {

    private final SkillLifecycleAppService skillLifecycleAppService;

    /**
     * 创建平台技能治理控制器。
     */
    public AdminSkillController(ApiResponseFactory responseFactory,
                                SkillLifecycleAppService skillLifecycleAppService) {
        super(responseFactory);
        this.skillLifecycleAppService = skillLifecycleAppService;
    }

    /**
     * 隐藏技能。
     */
    @PostMapping("/{skillId}/hide")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<LifecycleMutationResponse> hideSkill(@PathVariable Long skillId,
                                                             @RequestBody(required = false) AdminSkillActionRequest request,
                                                             @AuthenticationPrincipal PlatformPrincipal principal,
                                                             HttpServletRequest httpRequest) {
        var skill = skillLifecycleAppService.hideSkill(
                skillId,
                request != null ? request.reason() : null,
                principal.userId(),
                AuditRequestContext.from(httpRequest)
        );
        return ok("response.success.updated",
                new LifecycleMutationResponse(skill.getId(), null, "HIDE", skill.getStatus().name()));
    }

    /**
     * 恢复隐藏的技能。
     */
    @PostMapping("/{skillId}/unhide")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<LifecycleMutationResponse> unhideSkill(@PathVariable Long skillId,
                                                               @AuthenticationPrincipal PlatformPrincipal principal,
                                                               HttpServletRequest httpRequest) {
        var skill = skillLifecycleAppService.unhideSkill(
                skillId,
                principal.userId(),
                AuditRequestContext.from(httpRequest)
        );
        return ok("response.success.updated",
                new LifecycleMutationResponse(skill.getId(), null, "UNHIDE", skill.getStatus().name()));
    }

    /**
     * 撤回技能版本。
     */
    @PostMapping("/versions/{versionId}/yank")
    @PreAuthorize("hasAnyRole('SKILL_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<LifecycleMutationResponse> yankVersion(@PathVariable Long versionId,
                                                               @RequestBody(required = false) AdminSkillActionRequest request,
                                                               @AuthenticationPrincipal PlatformPrincipal principal,
                                                               HttpServletRequest httpRequest) {
        var version = skillLifecycleAppService.yankVersionById(
                versionId,
                request != null ? request.reason() : null,
                principal.userId(),
                AuditRequestContext.from(httpRequest)
        );
        return ok("response.success.updated",
                new LifecycleMutationResponse(version.getSkillId(), version.getId(), "YANK",
                        version.getStatus().name()));
    }
}
