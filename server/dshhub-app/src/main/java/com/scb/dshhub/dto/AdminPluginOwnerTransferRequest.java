package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 平台管理员转移插件归属人的请求体；created_by 不会被改写。 */
public record AdminPluginOwnerTransferRequest(
        @NotBlank @Size(max = 255) String ownerId) {
}
