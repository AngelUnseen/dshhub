package com.scb.dshhub.controller;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.shared.exception.DomainUnauthenticatedException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import java.util.Map;

/**
 * API 控制器基类。
 */
public abstract class BaseApiController {

    private final ApiResponseFactory responseFactory;

    /**
     * 创建API 控制器基类。
     */
    protected BaseApiController(ApiResponseFactory responseFactory) {
        this.responseFactory = responseFactory;
    }

    /**
     * 构建标准成功响应。
     */
    protected <T> ApiResponse<T> ok(String messageCode, T data, Object... args) {
        return responseFactory.ok(messageCode, data, args);
    }

    /**
     * 供需要自定 HTTP 状态码（202 等）的端点使用。
     */
    protected ApiResponseFactory responseFactory() {
        return responseFactory;
    }

    /**
     * 取已登录用户标识；未登录按插件链路的统一语义拒绝。
     *
     * <p>此前三个控制器各写一份同样的判空，三份实现唯一的差别是缩进。
     * 收敛到这里之后，「未登录」只有一种错误码与一组文案。
     */
    protected String requireActor(PlatformPrincipal principal) {
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new DomainUnauthenticatedException("plugin.error.unauthenticated",
                    "PLUGIN_AUTH_UNAUTHENTICATED", Map.of());
        }
        return principal.userId();
    }
}

