package com.scb.dshhub.dto.dshaudit;

/** DSH 四桶 token 用量 + 推理子集（读时投影，不落库）。 */
public record DshUsageResponse(
        long uncachedInputTokens,
        long outputTokens,
        long cacheReadTokens,
        long cacheWriteTokens,
        long reasoningTokens,
        long totalTokens
) {}
