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
 * 插件发布重试控制器。
 */
@RestController
@RequestMapping("/api/v1/plugins")
public class PluginPublishController extends BaseApiController {

    private final PluginPublishRetryService publishRetryService;

    /**
     * 创建插件发布重试控制器。
     */
    public PluginPublishController(PluginPublishRetryService publishRetryService,
                                   ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.publishRetryService = publishRetryService;
    }

    /**
     * 重试发布插件版本。
     */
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
