package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.SkillDeleteResponse;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.SkillDeleteAppService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 技能彻底删除控制器。
 */
@RestController
@RequestMapping("/api/v1/skills")
public class SkillDeleteController extends BaseApiController {

    private final SkillDeleteAppService skillDeleteAppService;

    /**
     * 创建技能彻底删除控制器。
     */
    public SkillDeleteController(SkillDeleteAppService skillDeleteAppService,
                                 ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.skillDeleteAppService = skillDeleteAppService;
    }

    /**
     * 按标识彻底删除技能。
     */
    @DeleteMapping("/id/{skillId}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<SkillDeleteResponse> deleteSkillById(@PathVariable Long skillId,
                                                            @AuthenticationPrincipal PlatformPrincipal principal,
                                                            HttpServletRequest request) {
        SkillDeleteAppService.DeleteResult result = skillDeleteAppService.deleteSkillById(
                skillId,
                principal.userId(),
                AuditRequestContext.from(request)
        );
        return ok("response.success.deleted", new SkillDeleteResponse(
                result.skillId(),
                result.namespace(),
                result.slug(),
                result.deleted()
        ));
    }

    /**
     * 按命名空间和名称彻底删除技能。
     */
    @DeleteMapping("/{namespace}/{slug}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<SkillDeleteResponse> deleteSkill(@PathVariable String namespace,
                                                        @PathVariable String slug,
                                                        @RequestParam(required = false) String ownerId,
                                                        @AuthenticationPrincipal PlatformPrincipal principal,
                                                        HttpServletRequest request) {
        SkillDeleteAppService.DeleteResult result = skillDeleteAppService.deleteSkill(
                namespace,
                slug,
                ownerId,
                principal.userId(),
                AuditRequestContext.from(request)
        );
        return ok("response.success.deleted", new SkillDeleteResponse(
                result.skillId(),
                result.namespace(),
                result.slug(),
                result.deleted()
        ));
    }
}
