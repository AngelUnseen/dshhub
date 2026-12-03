package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginDashboardPage;
import com.iflytek.dshhub.repository.PluginPageQueryRepository;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 个人插件工作台控制器。
 */
@RestController
@RequestMapping("/api/v1/dashboard")
public class PluginDashboardController extends BaseApiController {

    private final PluginPageQueryRepository pageQueryRepository;
    private final ApiResponseFactory responseFactory;

    /**
     * 创建个人插件工作台控制器。
     */
    public PluginDashboardController(PluginPageQueryRepository pageQueryRepository,
                                     ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pageQueryRepository = pageQueryRepository;
        this.responseFactory = responseFactory;
    }

    /**
     * 列出我提交的插件。
     */
    @GetMapping("/plugins")
    public ApiResponse<PluginDashboardPage> myPlugins(
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        PluginDashboardPage result = pageQueryRepository.loadOwnPage(
                principal == null ? null : principal.userId(),
                q,
                page == null ? 0 : page,
                size == null ? PluginPageQueryRepository.DEFAULT_DASHBOARD_PAGE_SIZE : size);
        return ok("response.success.read", result);
    }
}
