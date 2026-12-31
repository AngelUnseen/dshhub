package com.scb.dshhub.dto.dshaudit;

import java.time.Instant;

/** 原始事件列表（#7）：只返回脱敏摘要。 */
public record DshEventItemResponse(
        long seq,
        String type,
        Instant time,
        String lane,
        Integer turn,
        Integer step,
        String summary
) {}
