package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginErrorGuidance;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginPublishRetryRequest;
import com.iflytek.dshhub.ratelimit.RateLimit;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.plugin.PluginPublishRetryService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 手动重试发布端点（design §5.2 / §7.2，tasks.md T13）：
 * {@code POST /api/v1/plugins/{ns}/{slug}/versions/{version}/publish}，body {@code {action: "RETRY"}}。
 *
 * <p>控制器只做三件事：取可信身份、校验动作取值、转发给
 * {@link PluginPublishRetryService}（权限、前置、幂等与审计都在那里）。
 * 控制器<b>不手写错误体</b>（design §7.4.1 硬规则 1），一律抛结构化异常交统一处理器。
 */
@RestController
@RequestMapping("/api/v1/plugins")
public class PluginPublishController extends BaseApiController {

    private final PluginPublishRetryService publishRetryService;

    public PluginPublishController(PluginPublishRetryService publishRetryService,
                                   ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.publishRetryService = publishRetryService;
    }

    @PostMapping("/{namespace}/{slug}/versions/{version}/publish")
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<Void> retryPublish(
            @PathVariable("namespace") String namespace,
            @PathVariable("slug") String slug,
            @PathVariable("version") String version,
            @RequestBody(required = false) PluginPublishRetryRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest httpRequest) {
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated",
                    Map.of(PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
        if (request == null || !"RETRY".equals(request.action())) {
            throw new DomainBadRequestException("error.badRequest");
        }
        publishRetryService.retryPublish(namespace, slug, version, principal.userId(), roles,
                principal.platformRoles(), AuditRequestContext.from(httpRequest));
        return ok("response.success.updated", null);
    }
}
