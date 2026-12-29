package com.scb.dshhub.dto.dshaudit;

import java.time.Instant;
import java.util.List;

/** 详情元信息卡：只来自库内字段，不读 ZIP。 */
public record DshSessionDetailResponse(
        Long id,
        String sessionId,
        String title,
        String displayTitle,
        String userId,
        String userName,
        String dshApplicationVersion,
        Instant firstTurnStartAt,
        Instant sessionReceivedAt,
        String parseStatus,
        String parseError,
        Instant lastTurnEndAt,
        Long durationMs,
        long totalTokens,
        String sessionObjectKey,
        boolean archiveAvailable,
        List<String> warnings
) {}
