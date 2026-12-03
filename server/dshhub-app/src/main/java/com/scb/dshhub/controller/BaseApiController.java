package com.scb.dshhub.controller;

import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;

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
}
