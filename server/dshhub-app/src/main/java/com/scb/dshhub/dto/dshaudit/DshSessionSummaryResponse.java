package com.scb.dshhub.dto.dshaudit;

import java.time.Instant;

/** 会话审计列表行，只来自 dsh_session 库内字段，不读 ZIP。 */
public record DshSessionSummaryResponse(
        Long id,
        String sessionId,
        String title,
        String displayTitle,
        String userId,
        String userName,
        String dshApplicationVersion,
        Instant sessionCreatedAt,
        Instant sessionReceivedAt,
        String parseStatus,
        String parseError
) {}
