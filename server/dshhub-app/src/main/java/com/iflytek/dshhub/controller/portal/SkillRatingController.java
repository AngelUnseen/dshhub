package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.SkillRatingRequest;
import com.iflytek.dshhub.dto.SkillRatingStatusResponse;
import com.iflytek.dshhub.service.SkillSocialAppService;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.Optional;

/**
 * 技能评分控制器。
 */
@RestController
@RequestMapping({"/api/v1/skills", "/api/web/skills"})
public class SkillRatingController extends BaseApiController {

    private final SkillSocialAppService socialAppService;

    /**
     * 创建技能评分控制器。
     */
    public SkillRatingController(ApiResponseFactory responseFactory,
                                 SkillSocialAppService socialAppService) {
        super(responseFactory);
        this.socialAppService = socialAppService;
    }

    /**
     * 提交技能评分。
     */
    @PutMapping("/{skillId}/rating")
    public ApiResponse<Void> rateSkill(
            @PathVariable Long skillId,
            @Valid @RequestBody SkillRatingRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles) {
        socialAppService.rate(skillId, principal.userId(), request.score(), namespaceRoles, principal.platformRoles());
        return ok("response.success.updated", null);
    }

    /**
     * 获取当前用户的技能评分。
     */
    @GetMapping("/{skillId}/rating")
    public ApiResponse<SkillRatingStatusResponse> getUserRating(
            @PathVariable Long skillId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles) {
        Optional<Short> rating = socialAppService.getUserRating(skillId,
                principal != null ? principal.userId() : null, namespaceRoles,
                principal != null ? principal.platformRoles() : null);
        return ok(
                "response.success.read",
                new SkillRatingStatusResponse(
                        rating.orElse((short) 0),
                        rating.isPresent()
                )
        );
    }
}
