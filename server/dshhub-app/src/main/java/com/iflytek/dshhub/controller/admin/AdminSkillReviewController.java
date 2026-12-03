package com.iflytek.dshhub.controller.admin;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.SkillReviewModerationRequest;
import com.iflytek.dshhub.dto.SkillReviewResponse;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.SkillReviewAppService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 技能评价管理控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/skill-reviews")
@PreAuthorize("hasAnyRole('SKILL_ADMIN', 'SUPER_ADMIN')")
public class AdminSkillReviewController extends BaseApiController {

    private final SkillReviewAppService reviewAppService;

    /**
     * 创建技能评价管理控制器。
     */
    public AdminSkillReviewController(ApiResponseFactory responseFactory,
                                      SkillReviewAppService reviewAppService) {
        super(responseFactory);
        this.reviewAppService = reviewAppService;
    }

    /**
     * 隐藏技能评价。
     */
    @PostMapping("/{reviewId}/hide")
    public ApiResponse<SkillReviewResponse> hide(
            @PathVariable Long reviewId,
            @Valid @RequestBody(required = false) SkillReviewModerationRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest httpRequest) {
        return ok("response.success.updated", reviewAppService.hide(
                reviewId,
                principal.userId(),
                request != null ? request.reason() : null,
                AuditRequestContext.from(httpRequest)
        ));
    }

    /**
     * 恢复技能评价。
     */
    @PostMapping("/{reviewId}/restore")
    public ApiResponse<SkillReviewResponse> restore(
            @PathVariable Long reviewId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest httpRequest) {
        return ok("response.success.updated", reviewAppService.restore(
                reviewId,
                principal.userId(),
                AuditRequestContext.from(httpRequest)
        ));
    }
}
