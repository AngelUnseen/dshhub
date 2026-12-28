package com.scb.dshhub.dto.dshaudit;

import java.time.Instant;
import java.util.List;

/** 对话页签（#4）：按 DSH chat 口径折叠轮次、触发、过程、助手消息与轮尾用量。 */
public record DshConversationResponse(
        DshSessionStatsResponse stats,
        DshUsageResponse usage,
        int totalTurns,
        int fromTurn,
        int turnLimit,
        boolean hasMore,
        List<Turn> turns
) {
    public record Turn(
            int turn,
            Instant startedAt,
            Instant endedAt,
            Long durationMs,
            String endReason,
            Trigger trigger,
            UserMessage userMessage,
            Process process,
            List<AssistantMessage> assistantMessages,
            DshUsageResponse usage,
            List<Route> routes,
            Double cacheHitPercent
    ) {}

    public record Trigger(
            String kind,
            String label,
            String sourceKind,
            long seq,
            Instant time,
            String text
    ) {}

    public record UserMessage(
            long seq,
            Instant time,
            String text,
            List<Attachment> attachments
    ) {}

    public record Attachment(String name, String mediaType, long sizeBytes) {}

    public record Process(List<ProcessItem> items, long durationMs) {}

    public record ProcessItem(
            String kind,
            String label,
            int count,
            String status,
            String target,
            Long durationMs
    ) {}

    public record AssistantMessage(
            long seq,
            Instant time,
            Integer step,
            String status,
            Route model,
            Long durationMs,
            Long ttftMs,
            Long decodeMs,
            DshUsageResponse usage,
            List<Content> content
    ) {}

    public sealed interface Content permits TextContent, ToolCallContent {}

    public record TextContent(String kind, String text) implements Content {}

    public record ToolCallContent(
            String kind,
            String callId,
            String name,
            String arguments,
            String status,
            Long durationMs,
            String resultPreview,
            Long resultSeq,
            String error
    ) implements Content {}

    public record Route(String provider, String model) {}
}
