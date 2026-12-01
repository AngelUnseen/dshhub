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
 * 「我的插件」列表（{@code design §7.3} {@code GET /api/v1/dashboard/plugins}）。
 *
 * <p>三条口径：
 * <ol>
 *   <li><b>需登录</b>：安全链里显式声明为 {@code authenticated}（并在
 *       {@code RouteSecurityPolicyRegistry} 的 session-only 清单里登记，插件面一律不对 API token 开放）；</li>
 *   <li><b>只回自己的</b>：按 {@code plugin.created_by = 当前用户} 取，未上架状态也要能看到——
 *       作者视角看不到自己待审的插件是产品事故，不是"权限收紧"；</li>
 *   <li><b>带 {@code promptCopyCount}、不带浏览数与任何裁决字段</b>：与市场卡片、详情页
 *       读同一个 {@code plugin.prompt_copy_count}（三处同源）。</li>
 * </ol>
 *
 * <p>状态 / 裁决 / 命名空间 / 标签筛选属后续任务（T11 治理面与 T08 标签），本控制器
 * <b>不</b>先加这些参数：设计里的筛选必须与审核页同源，先加会分叉出第二套口径。
 */
@RestController
@RequestMapping("/api/v1/dashboard")
public class PluginDashboardController extends BaseApiController {

    private final PluginPageQueryRepository pageQueryRepository;
    private final ApiResponseFactory responseFactory;

    public PluginDashboardController(PluginPageQueryRepository pageQueryRepository,
                                     ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pageQueryRepository = pageQueryRepository;
        this.responseFactory = responseFactory;
    }

    /**
     * 我提交的插件。
     *
     * @param principal 安全链注入的调用方（该端点要求登录）
     * @param q 关键词（包名 / slug / 标题）
     * @param page 页码，从 0 开始
     * @param size 页大小，默认 20、上限 48
     * @return 条目页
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
