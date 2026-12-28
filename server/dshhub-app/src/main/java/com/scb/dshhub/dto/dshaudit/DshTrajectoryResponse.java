package com.scb.dshhub.dto.dshaudit;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/** 轨迹页签（#5）：按 DSH trajectory 口径生成的记录账本。 */
public record DshTrajectoryResponse(
        DshSessionStatsResponse stats,
        DshUsageResponse usage,
        int totalTurns,
        int fromTurn,
        int turnLimit,
        boolean hasMore,
        List<Turn> turns
) {
    @Schema(name = "DshTrajectoryTurn")
    public record Turn(
            int turn,
            Instant startedAt,
            Instant endedAt,
            Long durationMs,
            List<Record> records
    ) {}

    public record Record(
            String id,
            String type,
            Integer turn,
            Integer step,
            Integer requestNumber,
            String status,
            String label,
            String preview,
            Instant startedAt,
            Long durationMs,
            Long ttftMs,
            Long decodeMs,
            Object messageSource,
            String argumentsPreview,
            String resultPreview,
            DshUsageResponse usage,
            DshUsageResponse cumulativeUsage,
            DshConversationResponse.Route model,
            ToolInfo tool,
            List<Long> frameSeqs
    ) {}

    public record ToolInfo(String name, String callId, String target, boolean isError) {}
}
