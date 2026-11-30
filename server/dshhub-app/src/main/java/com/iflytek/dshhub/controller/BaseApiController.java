package com.iflytek.dshhub.controller;

import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;

/**
 * Minimal controller base class that centralizes access to the standard API response factory.
 */
public abstract class BaseApiController {

    private final ApiResponseFactory responseFactory;

    protected BaseApiController(ApiResponseFactory responseFactory) {
        this.responseFactory = responseFactory;
    }

    protected <T> ApiResponse<T> ok(String messageCode, T data, Object... args) {
        return responseFactory.ok(messageCode, data, args);
    }
}
