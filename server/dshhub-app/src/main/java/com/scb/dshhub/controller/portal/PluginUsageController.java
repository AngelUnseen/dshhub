package com.scb.dshhub.controller.portal;

import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.MessageResponse;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.plugin.PluginUsageAppService;
import java.util.Map;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件使用计数上报。
 *
 * <p>只有一个动作：详情页复制安装提示词时 +1。计数不参与任何状态机，因此单独一个控制器，
 * 不往 {@link PluginController} 的详情/版本读接口里塞写方法。
 *
 * <p>{@code /api/v1} 与 {@code /api/web} 双映射沿用插件面其余控制器的约定：浏览器会话走 web 前缀，
 * 外部调用走 v1。两个前缀都**匿名可调用**（见 {@code RouteSecurityPolicyRegistry}）：
 * 口径与技能侧下载一致——匿名访客的复制同样计入服务端计数，不做登录墙。
 */
@RestController
@RequestMapping({
        "/api/v1/plugins/{namespace}/{slug}/prompt-copies",
        "/api/web/plugins/{namespace}/{slug}/prompt-copies"
})
public class PluginUsageController extends BaseApiController {

    private final PluginUsageAppService pluginUsageAppService;

    public PluginUsageController(PluginUsageAppService pluginUsageAppService,
                                 ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginUsageAppService = pluginUsageAppService;
    }

    /**
     * 记录一次复制提示词
     *
     * <p>不限登录：{@code userId} 缺席即匿名调用方，计数照样发生（与技能下载同口径）。
     * 匿名防刷在 {@link RateLimit} 里按 IP + 签名 Cookie 限流，每个插件一个配额。
     */
    @PostMapping
    @RateLimit(category = "prompt-copy", authenticated = 120, anonymous = 30)
    public ApiResponse<MessageResponse> recordPromptCopy(
            @PathVariable String namespace,
            @PathVariable String slug,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok("response.success.created",
                pluginUsageAppService.recordPromptCopy(namespace, slug, userId,
                        userNsRoles != null ? userNsRoles : Map.of()));
    }
}
