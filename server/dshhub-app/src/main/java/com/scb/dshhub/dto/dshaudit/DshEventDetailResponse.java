package com.scb.dshhub.dto.dshaudit;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

/** 单帧详情（#8）：未知事件类型原样透传（脱敏后）。 */
public record DshEventDetailResponse(
        long seq,
        String type,
        Instant time,
        String lane,
        Integer turn,
        Integer step,
        boolean redacted,
        JsonNode payload
) {}
