package com.scb.dshhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 平台统一的响应信封。
 *
 * <p>{@code errorCode} 与 {@code details} 都是 {@code NON_NULL}：只有真正携带稳定码的错误
 * 才会出现这两个字段。技能侧不带码的异常保持历史的五字段形状，插件侧错误则通过
 * {@code errorCode} + {@code details} 暴露机器可读信息——两条链路共用同一个信封，
 * 不再有裸 {@code PluginError} 响应体。
 */
public record ApiResponse<T>(
        int code,
        String msg,
        T data,
        Instant timestamp,
        String requestId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String errorCode,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<String> errorArgs,
        @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, Object> details
) {
    public ApiResponse(int code, String msg, T data, Instant timestamp, String requestId) {
        this(code, msg, data, timestamp, requestId, null, null, null);
    }

    /** 兼容既有调用：只带稳定码、不带明细。 */
    public ApiResponse(int code, String msg, T data, Instant timestamp, String requestId,
                       String errorCode, List<String> errorArgs) {
        this(code, msg, data, timestamp, requestId, errorCode, errorArgs, null);
    }
}
