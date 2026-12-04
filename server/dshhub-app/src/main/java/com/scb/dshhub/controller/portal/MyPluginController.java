package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.exception.UnauthorizedException;
import com.scb.dshhub.service.plugin.MyPluginAppService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 个人插件工作台控制器。
 */
@RestController
@RequestMapping({"/api/v1/me/plugins", "/api/web/me/plugins"})
public class MyPluginController extends BaseApiController {

    private final MyPluginAppService myPluginAppService;

    /**
     * 创建个人插件工作台控制器。
     */
    public MyPluginController(MyPluginAppService myPluginAppService,
                              ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.myPluginAppService = myPluginAppService;
    }

    /**
     * 列出我提交的插件。
     */
    @GetMapping
    public ApiResponse<PageResponse<PluginSummaryResponse>> listMyPlugins(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) PluginStatus filter,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String namespace,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        if (principal == null) {
            throw new UnauthorizedException("error.auth.required");
        }

        return ok(
                "response.success.read",
                myPluginAppService.listMyPlugins(principal.userId(), page, size, filter, q, namespace)
        );
    }
}
