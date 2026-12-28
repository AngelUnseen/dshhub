package com.scb.dshhub.service.dshaudit;

import com.fasterxml.jackson.databind.JsonNode;
import com.scb.dshhub.dto.dshaudit.DshConversationResponse;
import com.scb.dshhub.dto.dshaudit.DshEventDetailResponse;
import com.scb.dshhub.dto.dshaudit.DshEventItemResponse;
import com.scb.dshhub.dto.dshaudit.DshSessionStatsResponse;
import com.scb.dshhub.dto.dshaudit.DshTrajectoryRecordDetailResponse;
import com.scb.dshhub.dto.dshaudit.DshTrajectoryResponse;
import com.scb.dshhub.dto.dshaudit.DshUsageResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 按 DSH 口径对 ZIP 事件日志做读时投影：对话、轨迹、检查器、原始事件与 sessionStats。
 *
 * <p>所有返回文本与 JSON 都经过 {@link DshAuditRedactor} 脱敏；未知事件类型透传，不因未知类型失败。
 */
@Component
public class DshSessionProjector {

    private static final Set<String> HUMAN_TRIGGERS = Set.of("user", "subagent");
    private static final int PREVIEW_LIMIT = 512;

    private final DshAuditRedactor redactor;

    public DshSessionProjector(DshAuditRedactor redactor) {
        this.redactor = redactor;
    }

    public DshUsageResponse usage(DshArchiveReader.ParsedSession parsed) {
        return sumUsage(parsed.events());
    }

    public DshSessionStatsResponse stats(DshArchiveReader.ParsedSession parsed) {
        List<DshArchiveReader.DshEvent> events = parsed.events();
        Map<Integer, Instant> stepStarts = new HashMap<>();
        Map<Integer, Long> stepTtft = new HashMap<>();
        Map<Integer, Instant> stepFirstToken = new HashMap<>();
        Map<String, Long> toolCalls = new LinkedHashMap<>();
        Set<Integer> countedTurns = new java.util.HashSet<>();
        long steps = 0;
        long llmMs = 0;
        long toolMs = 0;
        long decodeMs = 0;
        long decodeTokens = 0;
        long ttftMs = 0;

        for (DshArchiveReader.DshEvent event : events) {
            JsonNode data = event.data();
            String type = event.type();
            Integer turn = intValue(data, "turn");
            Integer step = intValue(data, "step");
            if ("turn/end".equals(type) && stepEndSteps(data) > 0 && turn != null) {
                countedTurns.add(turn);
            } else if ("step/end".equals(type)) {
                steps++;
                if (turn != null) {
                    countedTurns.add(turn);
                }
            } else if ("step/start".equals(type) && step != null && event.time() != null) {
                stepStarts.put(step, event.time());
            } else if ("assistant/attempt".equals(type) && step != null) {
                Long ttft = attemptTtft(data, stepStarts.get(step), event.time());
                if (ttft != null) {
                    stepTtft.put(step, ttft);
                    stepFirstToken.put(step, firstTokenTime(data, event.time()));
                }
            } else if ("assistant/message".equals(type) && step != null) {
                Instant started = stepStarts.get(step);
                if (started != null && event.time() != null) {
                    llmMs += Math.max(0, Duration.between(started, event.time()).toMillis());
                }
                JsonNode usage = data.path("usage");
                long output = Math.max(0, longValue(usage, "outputTokens", 0L));
                if (output > 0) {
                    decodeTokens += output;
                    Instant first = stepFirstToken.get(step);
                    if (first != null && event.time() != null) {
                        decodeMs += Math.max(0, Duration.between(first, event.time()).toMillis());
                    }
                }
            } else if ("tool/call".equals(type)) {
                String callId = text(data, "callId");
                if (callId != null && event.time() != null) {
                    toolCalls.put(callId, event.time().toEpochMilli());
                }
            } else if ("tool/result".equals(type)) {
                String callId = text(data.path("message").path("source"), "callId");
                Long started = toolCalls.get(callId);
                if (started != null && event.time() != null) {
                    toolMs += Math.max(0, event.time().toEpochMilli() - started);
                }
            }
        }
        long ttftSteps = stepTtft.size();
        for (Long ttft : stepTtft.values()) {
            ttftMs += ttft;
        }
        return new DshSessionStatsResponse(countedTurns.size(), steps, llmMs, toolMs,
                ttftMs, ttftSteps, decodeMs, decodeTokens);
    }

    public DshConversationResponse conversation(DshArchiveReader.ParsedSession parsed,
                                                int fromTurn, int turnLimit) {
        List<DshArchiveReader.DshEvent> events = parsed.events();
        Map<Integer, List<DshArchiveReader.DshEvent>> byTurn = groupByTurn(events);
        List<Integer> turns = byTurn.keySet().stream().sorted().toList();
        int totalTurns = turns.size();
        List<Integer> pageTurns = turns.stream()
                .filter(turn -> turn >= fromTurn)
                .limit(turnLimit)
                .toList();
        Map<String, DshArchiveReader.DshEvent> toolResults = toolResultsByCallId(events);

        List<DshConversationResponse.Turn> views = new ArrayList<>();
        for (int turn : pageTurns) {
            List<DshArchiveReader.DshEvent> frame = byTurn.get(turn);
            views.add(conversationTurn(turn, frame, toolResults));
        }
        return new DshConversationResponse(stats(parsed), usage(parsed), totalTurns,
                fromTurn, turnLimit, fromTurn + pageTurns.size() < totalTurns, views);
    }

    public DshTrajectoryResponse trajectory(DshArchiveReader.ParsedSession parsed,
                                            int fromTurn, int turnLimit) {
        List<DshArchiveReader.DshEvent> events = parsed.events();
        Map<Integer, List<DshArchiveReader.DshEvent>> byTurn = groupByTurn(events);
        List<Integer> turns = byTurn.keySet().stream().sorted().toList();
        int totalTurns = turns.size();
        List<Integer> pageTurns = turns.stream()
                .filter(turn -> turn >= fromTurn)
                .limit(turnLimit)
                .toList();
        Map<String, DshArchiveReader.DshEvent> toolResults = toolResultsByCallId(events);
        DshUsageResponse cumulative = new DshUsageResponse(0, 0, 0, 0, 0, 0);

        List<DshTrajectoryResponse.Turn> viewTurns = new ArrayList<>();
        for (int turn : pageTurns) {
            List<DshTrajectoryResponse.Record> records = new ArrayList<>();
            for (DshArchiveReader.DshEvent event : byTurn.get(turn)) {
                List<DshTrajectoryResponse.Record> emitted =
                        trajectoryRecords(event, toolResults, cumulative);
                records.addAll(emitted);
                for (DshTrajectoryResponse.Record record : emitted) {
                    if (record.usage() != null) {
                        cumulative = addUsage(cumulative, record.usage());
                    }
                }
            }
            List<DshArchiveReader.DshEvent> frame = byTurn.get(turn);
            Instant started = frame.stream().map(DshArchiveReader.DshEvent::time)
                    .filter(java.util.Objects::nonNull).min(Comparator.naturalOrder()).orElse(null);
            Instant ended = frame.stream().map(DshArchiveReader.DshEvent::time)
                    .filter(java.util.Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
            viewTurns.add(new DshTrajectoryResponse.Turn(turn, started, ended, betweenMs(started, ended), records));
        }
        return new DshTrajectoryResponse(stats(parsed), usage(parsed), totalTurns,
                fromTurn, turnLimit, fromTurn + pageTurns.size() < totalTurns, viewTurns);
    }

    public DshTrajectoryRecordDetailResponse recordDetail(DshArchiveReader.ParsedSession parsed,
                                                          String recordId) {
        long seq = parseRecordSeq(recordId);
        DshArchiveReader.DshEvent target = parsed.events().stream()
                .filter(event -> event.seq() == seq)
                .findFirst()
                .orElse(null);
        if (target == null) {
            return null;
        }
        Map<String, DshArchiveReader.DshEvent> toolResults = toolResultsByCallId(parsed.events());
        DshTrajectoryResponse.Record record = trajectoryRecords(target, toolResults, new DshUsageResponse(0, 0, 0, 0, 0, 0))
                .stream().findFirst().orElse(null);
        String type = target.type();
        DshTrajectoryRecordDetailResponse.Assistant assistant = null;
        DshTrajectoryRecordDetailResponse.ToolCall toolCall = null;
        DshTrajectoryRecordDetailResponse.SystemPrompt systemPrompt = null;
        if ("assistant/message".equals(type)) {
            assistant = assistantDetail(target, toolResults);
        } else if ("tool/call".equals(type)) {
            toolCall = toolCallDetail(target, toolResults.get(text(target.data(), "callId")));
        } else if ("request/header".equals(type)) {
            systemPrompt = systemPromptDetail(target.data());
        }
        return new DshTrajectoryRecordDetailResponse(
                record,
                assistant,
                toolCall,
                systemPrompt,
                new DshTrajectoryRecordDetailResponse.Options(false, null),
                new DshTrajectoryRecordDetailResponse.Raw(target.seq(), type, target.time(),
                        redactor.redact(target.raw())));
    }

    public List<DshEventItemResponse> eventItems(DshArchiveReader.ParsedSession parsed,
                                                 String type, int page, int size) {
        return parsed.events().stream()
                .filter(event -> type == null || type.equals(event.type()))
                .sorted(Comparator.comparingLong(DshArchiveReader.DshEvent::seq))
                .skip((long) page * size)
                .limit(size)
                .map(event -> new DshEventItemResponse(
                        event.seq(), event.type(), event.time(), lane(event.type()),
                        intValue(event.data(), "turn"), intValue(event.data(), "step"),
                        redactor.redact(preview(event.data(), PREVIEW_LIMIT))))
                .toList();
    }

    public long eventCount(DshArchiveReader.ParsedSession parsed, String type) {
        return parsed.events().stream()
                .filter(event -> type == null || type.equals(event.type()))
                .count();
    }

    public DshEventDetailResponse eventDetail(DshArchiveReader.ParsedSession parsed, long seq) {
        return parsed.events().stream()
                .filter(event -> event.seq() == seq)
                .findFirst()
                .map(event -> new DshEventDetailResponse(
                        event.seq(), event.type(), event.time(), lane(event.type()),
                        intValue(event.data(), "turn"), intValue(event.data(), "step"),
                        true, redactor.redact(event.raw())))
                .orElse(null);
    }

    // ---------- 对话投影 ----------

    private DshConversationResponse.Turn conversationTurn(
            int turn,
            List<DshArchiveReader.DshEvent> frame,
            Map<String, DshArchiveReader.DshEvent> toolResults) {
        DshArchiveReader.DshEvent firstUser = frame.stream()
                .filter(event -> "user/message".equals(event.type()))
                .findFirst().orElse(null);
        DshConversationResponse.Trigger trigger = null;
        DshConversationResponse.UserMessage userMessage = null;
        if (firstUser != null) {
            String sourceKind = text(firstUser.data().path("source"), "kind");
            String text = redactor.redact(messageText(firstUser.data()));
            trigger = new DshConversationResponse.Trigger(
                    sourceKind == null ? "other" : sourceKind,
                    triggerLabel(sourceKind),
                    sourceKind, firstUser.seq(), firstUser.time(), text);
            if ("user".equals(sourceKind)) {
                userMessage = new DshConversationResponse.UserMessage(
                        firstUser.seq(), firstUser.time(), text, attachmentsOf(firstUser.data()));
            }
        }
        Instant started = frame.stream().map(DshArchiveReader.DshEvent::time)
                .filter(java.util.Objects::nonNull).min(Comparator.naturalOrder()).orElse(null);
        Instant ended = frame.stream().map(DshArchiveReader.DshEvent::time)
                .filter(java.util.Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
        DshConversationResponse.Process process = processOf(frame, toolResults);

        Map<Integer, List<DshArchiveReader.DshEvent>> byStep = frame.stream()
                .filter(event -> intValue(event.data(), "step") != null)
                .collect(Collectors.groupingBy(event -> intValue(event.data(), "step"), LinkedHashMap::new, Collectors.toList()));
        List<DshConversationResponse.AssistantMessage> assistantMessages = new ArrayList<>();
        for (Map.Entry<Integer, List<DshArchiveReader.DshEvent>> stepEntry : byStep.entrySet()) {
            for (DshArchiveReader.DshEvent event : stepEntry.getValue()) {
                if (!"assistant/message".equals(event.type())) {
                    continue;
                }
                JsonNode data = event.data();
                JsonNode usage = data.path("usage");
                Instant stepStart = frame.stream()
                        .filter(e -> "step/start".equals(e.type()) && intValue(e.data(), "step") != null
                                && intValue(e.data(), "step").equals(stepEntry.getKey()))
                        .map(DshArchiveReader.DshEvent::time).filter(java.util.Objects::nonNull)
                        .findFirst().orElse(null);
                assistantMessages.add(new DshConversationResponse.AssistantMessage(
                        event.seq(), event.time(), stepEntry.getKey(),
                        Boolean.TRUE.equals(data.path("interrupted").asBoolean(false)) ? "interrupted" : "completed",
                        routeOf(data.path("message").path("source")),
                        betweenMs(stepStart, event.time()),
                        stepTtftOf(frame, stepEntry.getKey(), stepStart),
                        stepDecodeMsOf(frame, stepEntry.getKey(), event.time()),
                        usageOf(usage),
                        contentOf(data.path("message").path("content"), toolResults, redactor)));
            }
        }
        DshUsageResponse turnUsage = sumUsage(frame);
        List<DshConversationResponse.Route> routes = assistantMessages.stream()
                .map(DshConversationResponse.AssistantMessage::model)
                .filter(java.util.Objects::nonNull).distinct().toList();
        String endReason = frame.stream().filter(e -> "turn/end".equals(e.type()))
                .reduce((first, second) -> second)
                .map(e -> text(e.data().path("reason"), "kind"))
                .orElse("completed");
        return new DshConversationResponse.Turn(turn, started, ended, betweenMs(started, ended),
                endReason, trigger, userMessage, process, assistantMessages, turnUsage, routes,
                cacheHitPercent(turnUsage));
    }

    private DshConversationResponse.Process processOf(
            List<DshArchiveReader.DshEvent> frame,
            Map<String, DshArchiveReader.DshEvent> toolResults) {
        Map<String, DshConversationResponse.ProcessItem> items = new LinkedHashMap<>();
        long durationMs = 0;
        Map<Integer, Instant> stepStarts = new HashMap<>();
        for (DshArchiveReader.DshEvent event : frame) {
            Integer step = intValue(event.data(), "step");
            if ("step/start".equals(event.type()) && step != null && event.time() != null) {
                stepStarts.put(step, event.time());
            } else if ("step/end".equals(event.type()) && step != null) {
                Instant start = stepStarts.get(step);
                if (start != null && event.time() != null) {
                    durationMs += Math.max(0, Duration.between(start, event.time()).toMillis());
                }
            } else if ("assistant/message".equals(event.type())) {
                JsonNode content = event.data().path("message").path("content");
                if (content.isArray()) {
                    for (JsonNode part : content) {
                        String kind = text(part, "kind");
                        if ("reasoning".equals(kind)) {
                            addProcessItem(items, "thinking", "已完成分析", null, null);
                        }
                    }
                }
            } else if ("tool/call".equals(event.type())) {
                String name = text(event.data(), "name");
                KindLabel mapped = toolKind(name);
                String target = text(event.data(), "target");
                DshArchiveReader.DshEvent result = toolResults.get(text(event.data(), "callId"));
                String status = result == null ? null : (isError(result) ? "FAILED" : "OK");
                Long toolDuration = result == null || result.time() == null || event.time() == null
                        ? null : Math.max(0, result.time().toEpochMilli() - event.time().toEpochMilli());
                addProcessItem(items, mapped.kind(), mapped.label(), status, target, toolDuration);
            }
        }
        return new DshConversationResponse.Process(List.copyOf(items.values()), durationMs);
    }

    private void addProcessItem(Map<String, DshConversationResponse.ProcessItem> items,
                                String kind, String label, String status, String target) {
        addProcessItem(items, kind, label, status, target, null);
    }

    private void addProcessItem(Map<String, DshConversationResponse.ProcessItem> items,
                                String kind, String label, String status, String target, Long durationMs) {
        String key = kind + "|" + label + "|" + status + "|" + target;
        DshConversationResponse.ProcessItem existing = items.get(key);
        if (existing == null) {
            items.put(key, new DshConversationResponse.ProcessItem(kind, label, 1, status, target, durationMs));
        } else {
            items.put(key, new DshConversationResponse.ProcessItem(kind, label, existing.count() + 1,
                    status, target, durationMs == null ? existing.durationMs() : existing.durationMs() + durationMs));
        }
    }

    private List<DshConversationResponse.Content> contentOf(
            JsonNode content,
            Map<String, DshArchiveReader.DshEvent> toolResults,
            DshAuditRedactor redactor) {
        if (!content.isArray()) {
            return List.of();
        }
        List<DshConversationResponse.Content> parts = new ArrayList<>();
        for (JsonNode part : content) {
            String kind = text(part, "kind");
            if ("reasoning".equals(kind) || "text".equals(kind)) {
                parts.add(new DshConversationResponse.TextContent(kind, redactor.redact(text(part, "text"))));
            } else if ("tool-call".equals(kind)) {
                String callId = text(part, "callId");
                DshArchiveReader.DshEvent result = toolResults.get(callId);
                parts.add(new DshConversationResponse.ToolCallContent(
                        "tool-call", callId, text(part, "name"),
                        redactor.redact(text(part, "arguments")),
                        result == null ? null : (isError(result) ? "FAILED" : "OK"),
                        result == null || result.time() == null
                                ? null : betweenMs(part.has("time") ? instant(part.get("time")) : null, result.time()),
                        result == null ? null : redactor.redact(preview(result.data().path("message"), PREVIEW_LIMIT)),
                        result == null ? null : result.seq(),
                        result == null ? null : redactor.redact(errorText(result))));
            }
        }
        return List.copyOf(parts);
    }

    // ---------- 轨迹投影 ----------

    private List<DshTrajectoryResponse.Record> trajectoryRecords(
            DshArchiveReader.DshEvent event,
            Map<String, DshArchiveReader.DshEvent> toolResults,
            DshUsageResponse cumulative) {
        String type = event.type();
        JsonNode data = event.data();
        String id = "e-" + event.seq();
        Integer turn = intValue(data, "turn");
        Integer step = intValue(data, "step");
        String label;
        String preview = null;
        String recordType = null;
        String status = "completed";
        DshUsageResponse usage = null;
        DshConversationResponse.Route model = null;
        DshTrajectoryResponse.ToolInfo tool = null;
        Object messageSource = null;
        String argumentsPreview = null;
        String resultPreview = null;
        Long ttftMs = null;
        Long decodeMs = null;

        switch (type == null ? "" : type) {
            case "request/header" -> {
                recordType = "system";
                label = "初始系统提示词";
                preview = redactor.redact(preview(data.path("systemPrompt"), PREVIEW_LIMIT));
            }
            case "user/message" -> {
                String sourceKind = text(data.path("source"), "kind");
                if (HUMAN_TRIGGERS.contains(sourceKind)) {
                    recordType = "user";
                    label = "用户";
                } else {
                    recordType = "context";
                    label = "上下文";
                }
                preview = redactor.redact(preview(data, PREVIEW_LIMIT));
                messageSource = redactor.redact(data.path("source").deepCopy());
            }
            case "compaction/summary", "compaction/start", "compaction/end" -> {
                recordType = "compacted";
                label = "上下文压缩";
                preview = redactor.redact(preview(data, PREVIEW_LIMIT));
            }
            case "assistant/message" -> {
                recordType = "assistant";
                label = "助手";
                preview = redactor.redact(preview(data.path("message"), PREVIEW_LIMIT));
                usage = usageOf(data.path("usage"));
                model = routeOf(data.path("message").path("source"));
                status = Boolean.TRUE.equals(data.path("interrupted").asBoolean(false)) ? "failed" : "completed";
            }
            case "tool/call" -> {
                recordType = "tool";
                String name = text(data, "name");
                label = name == null ? "工具" : name;
                argumentsPreview = redactor.redact(preview(data.path("arguments"), PREVIEW_LIMIT));
                DshArchiveReader.DshEvent result = toolResults.get(text(data, "callId"));
                if (result != null) {
                    status = isError(result) ? "failed" : "completed";
                    resultPreview = redactor.redact(preview(result.data().path("message"), PREVIEW_LIMIT));
                }
                tool = new DshTrajectoryResponse.ToolInfo(name, text(data, "callId"),
                        text(data, "target"), "failed".equals(status));
            }
            default -> {
                return List.of(); // 其余生命周期事件不进入账本，但在 #7/#8 原始事件中透传
            }
        }
        DshTrajectoryResponse.Record record = new DshTrajectoryResponse.Record(
                id, recordType, turn, step, null, status, label, preview,
                event.time(), null, ttftMs, decodeMs, messageSource, argumentsPreview, resultPreview,
                usage, usage == null ? null : addUsage(cumulative, usage), model, tool, List.of(event.seq()));
        return List.of(record);
    }

    private DshTrajectoryRecordDetailResponse.Assistant assistantDetail(
            DshArchiveReader.DshEvent event,
            Map<String, DshArchiveReader.DshEvent> toolResults) {
        JsonNode content = event.data().path("message").path("content");
        StringBuilder reasoning = new StringBuilder();
        StringBuilder text = new StringBuilder();
        List<DshConversationResponse.ToolCallContent> calls = new ArrayList<>();
        if (content.isArray()) {
            for (JsonNode part : content) {
                String kind = text(part, "kind");
                if ("reasoning".equals(kind)) {
                    reasoning.append(redactor.redact(text(part, "text")));
                } else if ("text".equals(kind)) {
                    text.append(redactor.redact(text(part, "text")));
                }
            }
        }
        calls.addAll(contentOf(content, toolResults, redactor).stream()
                .filter(DshConversationResponse.ToolCallContent.class::isInstance)
                .map(DshConversationResponse.ToolCallContent.class::cast).toList());
        return new DshTrajectoryRecordDetailResponse.Assistant(
                reasoning.toString(), text.toString(), List.copyOf(calls));
    }

    private DshTrajectoryRecordDetailResponse.ToolCall toolCallDetail(
            DshArchiveReader.DshEvent call,
            DshArchiveReader.DshEvent result) {
        JsonNode schema = call.data().get("schema");
        return new DshTrajectoryRecordDetailResponse.ToolCall(
                redactor.redact(call.data().path("arguments")),
                schema != null && !schema.isNull() && !schema.isMissingNode(),
                result == null ? null : redactor.redact(preview(result.data().path("message"), 4096)),
                result == null ? null : redactor.redact(errorText(result)));
    }

    private DshTrajectoryRecordDetailResponse.SystemPrompt systemPromptDetail(JsonNode data) {
        JsonNode tools = data.path("tools");
        List<String> names = new ArrayList<>();
        if (tools.isArray()) {
            for (JsonNode tool : tools) {
                String name = text(tool, "name");
                if (name != null) {
                    names.add(name);
                }
            }
        }
        return new DshTrajectoryRecordDetailResponse.SystemPrompt(
                redactor.redact(preview(data.path("systemPrompt"), 8192)), List.copyOf(names));
    }

    // ---------- 公共计算 ----------

    private Map<Integer, List<DshArchiveReader.DshEvent>> groupByTurn(
            List<DshArchiveReader.DshEvent> events) {
        return events.stream()
                .filter(event -> intValue(event.data(), "turn") != null)
                .collect(Collectors.groupingBy(event -> intValue(event.data(), "turn"),
                        TreeMap::new, Collectors.toList()));
    }

    private Map<String, DshArchiveReader.DshEvent> toolResultsByCallId(
            List<DshArchiveReader.DshEvent> events) {
        Map<String, DshArchiveReader.DshEvent> results = new LinkedHashMap<>();
        for (DshArchiveReader.DshEvent event : events) {
            if ("tool/result".equals(event.type())) {
                String callId = text(event.data().path("message").path("source"), "callId");
                if (callId != null) {
                    results.put(callId, event);
                }
            }
        }
        return results;
    }

    private DshUsageResponse sumUsage(List<DshArchiveReader.DshEvent> events) {
        DshUsageResponse total = new DshUsageResponse(0, 0, 0, 0, 0, 0);
        for (DshArchiveReader.DshEvent event : events) {
            if ("assistant/message".equals(event.type())) {
                total = addUsage(total, usageOf(event.data().path("usage")));
            }
        }
        return total;
    }

    private DshUsageResponse addUsage(DshUsageResponse a, DshUsageResponse b) {
        return new DshUsageResponse(
                a.uncachedInputTokens() + b.uncachedInputTokens(),
                a.outputTokens() + b.outputTokens(),
                a.cacheReadTokens() + b.cacheReadTokens(),
                a.cacheWriteTokens() + b.cacheWriteTokens(),
                a.reasoningTokens() + b.reasoningTokens(),
                a.totalTokens() + b.totalTokens());
    }

    private DshUsageResponse usageOf(JsonNode usage) {
        if (usage == null || !usage.isObject()) {
            return new DshUsageResponse(0, 0, 0, 0, 0, 0);
        }
        long uncached = Math.max(0, longValue(usage, "uncachedInputTokens",
                longValue(usage, "inputTokens", 0L)));
        long output = Math.max(0, longValue(usage, "outputTokens", 0L));
        long cacheRead = Math.max(0, longValue(usage, "cacheReadTokens", 0L));
        long cacheWrite = Math.max(0, longValue(usage, "cacheWriteTokens", 0L));
        long reasoning = Math.max(0, longValue(usage, "reasoningTokens", 0L));
        return new DshUsageResponse(uncached, output, cacheRead, cacheWrite, reasoning,
                uncached + output + cacheRead + cacheWrite);
    }

    private Double cacheHitPercent(DshUsageResponse usage) {
        long denominator = usage.uncachedInputTokens() + usage.cacheReadTokens() + usage.cacheWriteTokens();
        return denominator == 0 ? null : Math.round(1000.0 * usage.cacheReadTokens() / denominator) / 10.0;
    }

    private Long attemptTtft(JsonNode attempt, Instant stepStart, Instant attemptTime) {
        JsonNode stream = attempt.path("stream");
        if (stepStart == null || !stream.isObject()) {
            return null;
        }
        Instant first = firstTokenTime(attempt, attemptTime);
        return first == null ? null : Math.max(0, Duration.between(stepStart, first).toMillis());
    }

    private Instant firstTokenTime(JsonNode eventData, Instant fallback) {
        JsonNode stream = eventData.path("stream");
        if (!stream.isObject()) {
            return null;
        }
        Long time0 = longValue(stream, "time0", null);
        if (time0 == null && fallback != null) {
            time0 = fallback.toEpochMilli();
        }
        JsonNode dt = stream.get("dt");
        if (time0 == null || dt == null || !dt.isArray() || dt.isEmpty()) {
            return null;
        }
        long delta = 0;
        for (JsonNode item : dt) {
            if (item.isNumber() && item.asLong() > 0) {
                delta = item.asLong();
                break;
            }
        }
        return delta > 0 ? Instant.ofEpochMilli(time0 + delta) : null;
    }

    private Long stepTtftOf(List<DshArchiveReader.DshEvent> frame, int step, Instant stepStart) {
        if (stepStart == null) {
            return null;
        }
        for (DshArchiveReader.DshEvent event : frame) {
            if ("assistant/attempt".equals(event.type()) && stepEquals(event.data(), step)) {
                Long ttft = attemptTtft(event.data(), stepStart, event.time());
                if (ttft != null) {
                    return ttft;
                }
            }
        }
        return null;
    }

    private Long stepDecodeMsOf(List<DshArchiveReader.DshEvent> frame, int step, Instant messageTime) {
        if (messageTime == null) {
            return null;
        }
        for (DshArchiveReader.DshEvent event : frame) {
            if ("assistant/attempt".equals(event.type()) && stepEquals(event.data(), step)) {
                Instant first = firstTokenTime(event.data(), event.time());
                if (first != null) {
                    return Math.max(0, Duration.between(first, messageTime).toMillis());
                }
            }
        }
        return null;
    }

    private int stepEndSteps(JsonNode data) {
        return 1;
    }

    private boolean stepEquals(JsonNode data, int step) {
        Integer value = intValue(data, "step");
        return value != null && value == step;
    }

    private DshConversationResponse.Route routeOf(JsonNode source) {
        if (source == null || !source.isObject()) {
            return null;
        }
        String provider = text(source, "provider");
        String model = text(source, "model");
        return provider == null && model == null ? null : new DshConversationResponse.Route(provider, model);
    }

    private List<DshConversationResponse.Attachment> attachmentsOf(JsonNode data) {
        JsonNode content = data.path("content");
        List<DshConversationResponse.Attachment> items = new ArrayList<>();
        if (content.isArray()) {
            for (JsonNode part : content) {
                if ("image".equals(text(part, "kind")) || "attachment".equals(text(part, "kind"))) {
                    items.add(new DshConversationResponse.Attachment(
                            redactor.redact(text(part, "name")),
                            text(part, "mediaType"), longValue(part, "sizeBytes", 0L)));
                }
            }
        }
        return List.copyOf(items);
    }

    private String messageText(JsonNode data) {
        JsonNode content = data.path("content");
        if (!content.isArray()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (JsonNode part : content) {
            String value = text(part, "text");
            if (value != null && !value.isBlank()) {
                if (!builder.isEmpty()) {
                    builder.append('\n');
                }
                builder.append(value);
            }
        }
        return builder.toString();
    }

    private String preview(JsonNode node, int limit) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        String raw = node.isTextual() ? node.asText() : node.toString();
        String collapsed = raw.replaceAll("\\s+", " ").trim();
        return collapsed.length() <= limit ? collapsed : collapsed.substring(0, limit) + "…";
    }

    private String triggerLabel(String kind) {
        if (kind == null) {
            return "收到执行请求";
        }
        return switch (kind) {
            case "user" -> "收到执行请求";
            case "subagent" -> "子任务状态更新";
            case "goal" -> "目标";
            case "schedule" -> "定时任务";
            case "job" -> "后台任务";
            case "webhook" -> "Webhook";
            case "plugin" -> "插件";
            default -> "其他触发";
        };
    }

    private KindLabel toolKind(String name) {
        if (name == null) {
            return new KindLabel("tools", "已调用工具");
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("read")) {
            return new KindLabel("read", "已读取文件");
        }
        if (lower.contains("grep") || lower.contains("search") || lower.contains("glob")) {
            return new KindLabel("search", "已搜索代码");
        }
        if (lower.contains("bash") || lower.contains("shell") || lower.contains("command")) {
            return new KindLabel("commands", "执行了命令");
        }
        if (lower.contains("write")) {
            return new KindLabel("write", "已写入文件");
        }
        if (lower.contains("edit") || lower.contains("patch")) {
            return new KindLabel("edit", "已编辑文件");
        }
        return new KindLabel("tools", "已调用工具");
    }

    private record KindLabel(String kind, String label) {}

    private String lane(String type) {
        if (type == null) {
            return "SYSTEM";
        }
        return switch (type) {
            case "user/message", "turn/start", "turn/end" -> "USER";
            case "assistant/message", "assistant/attempt", "request/header" -> "MODEL";
            case "tool/call", "tool/result" -> "TOOL";
            default -> "SYSTEM";
        };
    }

    private boolean isError(DshArchiveReader.DshEvent result) {
        JsonNode message = result.data().path("message");
        return Boolean.TRUE.equals(message.get("isError").asBoolean(false))
                || result.data().has("error");
    }

    private String errorText(DshArchiveReader.DshEvent result) {
        JsonNode error = result.data().get("error");
        return error == null || error.isNull() ? null : preview(error, PREVIEW_LIMIT);
    }

    private String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private Integer intValue(JsonNode node, String field) {
        Long value = longValue(node, field, null);
        return value == null ? null : Math.toIntExact(value);
    }

    private Long longValue(JsonNode node, String field, Long fallback) {
        if (node == null || !node.isObject()) {
            return fallback;
        }
        JsonNode value = node.get(field);
        if (value != null && value.isNumber()) {
            return value.asLong();
        }
        return fallback;
    }

    private Instant instant(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            return node.isNumber() ? Instant.ofEpochMilli(node.asLong()) : Instant.parse(node.asText());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Long betweenMs(Instant start, Instant end) {
        return start == null || end == null ? null : Math.max(0, Duration.between(start, end).toMillis());
    }

    private long parseRecordSeq(String recordId) {
        if (recordId == null || !recordId.startsWith("e-")) {
            return -1;
        }
        try {
            return Long.parseLong(recordId.substring(2));
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
