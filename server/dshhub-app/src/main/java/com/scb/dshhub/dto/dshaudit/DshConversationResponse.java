package com.scb.dshhub.dto.dshaudit;

import io.swagger.v3.oas.annotations.media.Schema;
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
    @Schema(name = "DshConversationTurn")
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

    @Schema(name = "DshConversationTrigger")
    public record Trigger(
            String kind,
            String label,
            String sourceKind,
            long seq,
            Instant time,
            String text
    ) {}

    @Schema(name = "DshConversationUserMessage")
    public record UserMessage(
            long seq,
            Instant time,
            String text,
            List<Attachment> attachments
    ) {}

    @Schema(name = "DshConversationAttachment")
    public record Attachment(String name, String mediaType, long sizeBytes) {}

    @Schema(name = "DshConversationProcess")
    public record Process(List<ProcessItem> items, long durationMs) {}

    @Schema(name = "DshConversationProcessItem")
    public record ProcessItem(
            String kind,
            String label,
            int count,
            String status,
            String target,
            Long durationMs
    ) {}

    @Schema(name = "DshConversationAssistantMessage")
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

    @Schema(name = "DshConversationContent", oneOf = {TextContent.class, ToolCallContent.class})
    public sealed interface Content permits TextContent, ToolCallContent {}

    @Schema(name = "DshConversationTextContent")
    public record TextContent(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"text", "reasoning"})
            String kind,
            String text
    ) implements Content {}

    public record ToolCallContent(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"tool-call"})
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
