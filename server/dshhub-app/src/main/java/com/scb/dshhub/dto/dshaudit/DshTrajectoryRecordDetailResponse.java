package com.scb.dshhub.dto.dshaudit;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

/** 轨迹记录检查器（#6）：未捕获的选项以 recorded=false 表示，不编造默认值。 */
public record DshTrajectoryRecordDetailResponse(
        DshTrajectoryResponse.Record record,
        Assistant assistant,
        ToolCall toolCall,
        SystemPrompt systemPrompt,
        Options options,
        Raw raw
) {
    public record Assistant(String reasoning, String text, List<DshConversationResponse.ToolCallContent> toolCalls) {}

    public record ToolCall(JsonNode arguments, boolean schemaAvailable, String result, String error) {}

    public record SystemPrompt(String text, List<String> tools) {}

    public record Options(boolean recorded, JsonNode value) {}

    public record Raw(long seq, String type, Instant time, JsonNode payload) {}
}
