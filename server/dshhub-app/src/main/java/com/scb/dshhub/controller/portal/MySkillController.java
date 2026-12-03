package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.SkillSummaryResponse;
import com.scb.dshhub.exception.UnauthorizedException;
import com.scb.dshhub.service.MySkillAppService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 当前用户的技能列表控制器。
 */
@RestController
@RequestMapping({"/api/v1/me/skills", "/api/web/me/skills"})
public class MySkillController extends BaseApiController {

    private final MySkillAppService mySkillAppService;

    /**
     * 创建当前用户的技能列表控制器。
     */
    public MySkillController(MySkillAppService mySkillAppService, ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.mySkillAppService = mySkillAppService;
    }

    /**
     * 列出我的技能。
     */
    @GetMapping
    public ApiResponse<PageResponse<SkillSummaryResponse>> listMySkills(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String filter,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String namespace,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        if (principal == null) {
            throw new UnauthorizedException("error.auth.required");
        }

        return ok(
                "response.success.read",
                mySkillAppService.listMySkills(principal.userId(), page, size, filter, q, namespace, principal.platformRoles())
        );
    }
}
