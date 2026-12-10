package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotNull;
import java.time.Instant;

/** 插件头像暂存结果；形状与 {@link SkillAvatarUploadResponse} 完全一致，前端可共用同一套暂存逻辑。 */
public record PluginAvatarUploadResponse(@NotNull String uploadId, @NotNull String previewUrl,
                                         @NotNull Instant expiresAt) {
}
