package com.scb.dshhub.controller;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.exception.UnauthorizedException;
import jakarta.servlet.http.HttpServletRequest;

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
     * 检查用户是否登录
     *
     * @param principal 认证信息
     */
    protected void requiredLogin(PlatformPrincipal principal) {
        if (principal == null) {
            throw new UnauthorizedException("error.auth.required");
        }
    }

    /**
     * 检查用户是否登录，防机器人
     */
    protected void requiredLogin(PlatformPrincipal principal, HttpServletRequest request) {
        if (principal == null || "api_token".equals(principal.oauthProvider()) || request.getSession(false) == null) {
            throw new UnauthorizedException("error.auth.required");
        }
    }
}

