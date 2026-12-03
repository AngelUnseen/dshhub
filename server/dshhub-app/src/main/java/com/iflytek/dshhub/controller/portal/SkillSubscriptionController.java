package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.domain.social.SkillSubscriptionService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 技能订阅控制器。
 */
@RestController
@RequestMapping({"/api/v1/skills", "/api/web/skills"})
public class SkillSubscriptionController extends BaseApiController {

    private final SkillSubscriptionService skillSubscriptionService;

    /**
     * 创建技能订阅控制器。
     */
    public SkillSubscriptionController(ApiResponseFactory responseFactory,
                                       SkillSubscriptionService skillSubscriptionService) {
        super(responseFactory);
        this.skillSubscriptionService = skillSubscriptionService;
    }

    /**
     * 订阅技能。
     */
    @PutMapping("/{skillId}/subscription")
    public ApiResponse<Void> subscribeSkill(
            @PathVariable Long skillId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        skillSubscriptionService.subscribe(skillId, principal.userId());
        return ok("response.success.updated", null);
    }

    /**
     * 取消订阅技能。
     */
    @DeleteMapping("/{skillId}/subscription")
    public ApiResponse<Void> unsubscribeSkill(
            @PathVariable Long skillId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        skillSubscriptionService.unsubscribe(skillId, principal.userId());
        return ok("response.success.updated", null);
    }

    /**
     * 查询技能订阅状态。
     */
    @GetMapping("/{skillId}/subscription")
    public ApiResponse<Boolean> checkSubscribed(
            @PathVariable Long skillId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        if (principal == null) {
            return ok("response.success.read", false);
        }
        boolean subscribed = skillSubscriptionService.isSubscribed(skillId, principal.userId());
        return ok("response.success.read", subscribed);
    }
}
