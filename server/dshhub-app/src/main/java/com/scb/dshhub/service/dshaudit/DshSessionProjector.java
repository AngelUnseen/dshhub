package com.scb.dshhub.service.dshaudit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.service.dshaudit.DshArchiveReader.DshEvent;
import com.scb.dshhub.dto.dshaudit.DshConversationResponse;
import com.scb.dshhub.dto.dshaudit.DshEventDetailResponse;
import com.scb.dshhub.dto.dshaudit.DshEventItemResponse;
import com.scb.dshhub.dto.dshaudit.DshEventStreamResponse;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 按 DSH 口径对 ZIP 事件日志做读时投影：对话、轨迹、检查器、原始事件与 sessionStats。
 *
 * <p>所有返回文本与 JSON 都经过 {@link DshAuditRedactor} 脱敏；未知事件类型透传，不因未知类型失败。
 */
@Component
public class DshSessionProjector {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern PATCH_FILE = Pattern.compile("\\*\\*\\* (?:Update|Add|Delete) File: ([^\\n]+)");
    private static final List<String> TARGET_KEYS = List.of(
            "description", "title", "objective", "query", "prompt", "question", "method", "action",
            "name", "pattern", "path", "target");
    private static final int PREVIEW_LIMIT = 512;

    private final DshAuditRedactor redactor;

    public DshSessionProjector(DshAuditRedactor redactor) {
        this.redactor = redactor;
    }

    public DshUsageResponse usage(DshArchiveReader.ParsedSession parsed) {
        return sumUsage(parsed.events());
    }

    // 步号在新一轮从头开始，请求号则贯穿整个会话。
    private record Step(int turn, int step) {}

    private final class Projection {
        final Map<Integer, List<DshEvent>> turns = new TreeMap<>();
        final Map<Long, Step> positions = new HashMap<>();
        final Map<Step, Instant> starts = new HashMap<>();
        final Map<Step, Instant> firstTokens = new HashMap<>();
        final Map<Step, Integer> requests = new HashMap<>();
        final Map<Long, Integer> requestBySeq = new HashMap<>();
        final Set<Long> followUpUsers = new java.util.HashSet<>();
        final Map<Step, JsonNode> options = new HashMap<>();
        final Map<String, DshEvent> calls = new HashMap<>();
        final Map<String, DshEvent> results = new HashMap<>();
        final Map<Long, JsonNode> headers = new HashMap<>();
        final Set<Long> systemUpdates = new java.util.HashSet<>();
        final Set<Long> mergedHeaders = new java.util.HashSet<>();
        final DshSessionStatsResponse stats;
        DshUsageResponse usage = new DshUsageResponse(0, 0, 0, 0, 0, 0);

        Projection(List<DshEvent> events) {
            Integer activeTurn = null;
            Integer activeStep = null;
            DshEvent system = null;
            boolean seenSystem = false;
            Set<Integer> completed = new java.util.HashSet<>();
            Set<Integer> humanTurns = new java.util.HashSet<>();
            long steps = 0, llm = 0, tool = 0, ttft = 0, samples = 0, decode = 0, tokens = 0;
            int requestCount = 0;
            for (DshEvent event : events) {
                JsonNode data = event.data();
                String type = event.type();
                Integer turn = intValue(data, "turn");
                Integer step = intValue(data, "step");
                if ("turn/start".equals(type)) {
                    activeTurn = turn;
                    activeStep = null;
                    system = null;
                }
                if ("step/start".equals(type)) activeStep = step;
                // 活跃轮次/步骤优先：旧轮次残留事件（如 workspace/changes）可能携带过期的 turn/step。
                if (activeTurn != null) turn = activeTurn;
                if (activeStep != null) step = activeStep;
                if (turn == null) continue;
                List<DshEvent> frame = turns.computeIfAbsent(turn, ignored -> new ArrayList<>());
                frame.add(event);
                Step key = new Step(turn, step == null ? -1 : step);
                positions.put(event.seq(), key);
                switch (type == null ? "" : type) {
                    case "turn/end" -> {
                        activeTurn = null;
                        activeStep = null;
                        system = null;
                    }
                    case "step/start" -> starts.put(key, event.time());
                    case "step/end" -> {
                        activeStep = null;
                        completed.add(turn);
                        steps++;
                    }
                    case "system/message" -> {
                        system = event;
                        if (seenSystem) systemUpdates.add(event.seq());
                        seenSystem = true;
                    }
                    case "request/header" -> {
                        JsonNode header = data.has("header") ? data.path("header") : data;
                        if (system != null) {
                            mergedHeaders.add(event.seq());
                            headers.put(system.seq(), header);
                            system = null;
                        } else if (header.hasNonNull("systemPrompt")) {
                            if (seenSystem) systemUpdates.add(event.seq());
                            seenSystem = true;
                        } else {
                            mergedHeaders.add(event.seq());
                        }
                        if (header.hasNonNull("options")) options.put(key, header.get("options"));
                    }
                    case "assistant/attempt" -> {
                        Instant first = firstTokenTime(data, event.time());
                        if (first != null) firstTokens.put(key, first);
                    }
                    case "assistant/message" -> {
                        int requestNo = ++requestCount;
                        requests.put(key, requestNo);
                        requestBySeq.put(event.seq(), requestNo);
                        if (data.hasNonNull("options")) options.put(key, data.get("options"));
                        DshUsageResponse delta = usageOf(data.path("usage"));
                        usage = addUsage(usage, delta);
                        Instant start = starts.get(key);
                        Long elapsed = betweenMs(start, event.time());
                        if (elapsed != null) llm += elapsed;
                        Instant first = firstTokenTime(data, event.time());
                        if (first != null) firstTokens.put(key, first);
                        first = firstTokens.get(key);
                        if (first != null && start != null) {
                            ttft += betweenMs(start, first);
                            samples++;
                        }
                        if (delta.outputTokens() > 0 && first != null && event.time() != null) {
                            tokens += delta.outputTokens();
                            decode += betweenMs(first, event.time());
                        }
                    }
                    case "user/message" -> {
                        // 每轮第一条 user/message 是触发源；其余人类消息（含非用户触发轮次里的追加消息）单独标注。
                        boolean firstInTurn = humanTurns.add(turn);
                        if (!firstInTurn && "user".equals(text(data.path("source"), "kind"))) {
                            followUpUsers.add(event.seq());
                        }
                    }
                    case "tool/call" -> {
                        String id = text(data, "callId");
                        if (id != null) calls.put(id, event);
                    }
                    case "tool/result" -> {
                        JsonNode message = data.path("message");
                        String id = text(message.path("source"), "callId");
                        if (id == null) id = text(message, "toolCallId");
                        if (id == null) break;
                        results.put(id, event);
                        DshEvent call = calls.get(id);
                        Long elapsed = call == null ? null : betweenMs(call.time(), event.time());
                        if (elapsed != null) tool += elapsed;
                    }
                    default -> { }
                }
            }
            stats = new DshSessionStatsResponse(completed.size(), steps, llm, tool, ttft, samples, decode, tokens);
        }

        List<Integer> page(int from, int limit) {
            return turns.keySet().stream().filter(n -> n >= from).limit(limit).toList();
        }

        boolean more(List<Integer> page) {
            return !page.isEmpty() && turns.keySet().stream().anyMatch(n -> n > page.get(page.size() - 1));
        }
    }

    public DshSessionStatsResponse stats(DshArchiveReader.ParsedSession parsed) {
        return new Projection(parsed.events()).stats;
    }

    public DshConversationResponse conversation(DshArchiveReader.ParsedSession parsed, int fromTurn, int turnLimit) {
        Projection p = new Projection(parsed.events());
        List<Integer> page = p.page(fromTurn, turnLimit);
        var views = page.stream().map(n -> conversationTurn(n, p.turns.get(n), p)).toList();
        return new DshConversationResponse(p.stats, p.usage, p.turns.size(), fromTurn, turnLimit, p.more(page), views);
    }

    public DshTrajectoryResponse trajectory(DshArchiveReader.ParsedSession parsed, int fromTurn, int turnLimit) {
        Projection p = new Projection(parsed.events());
        List<Integer> page = p.page(fromTurn, turnLimit);
        List<DshTrajectoryResponse.Turn> views = new ArrayList<>();
        for (int turn : page) {
            List<DshEvent> frame = p.turns.get(turn);
            var records = frame.stream().map(e -> trajectoryRecord(e, p)).filter(java.util.Objects::nonNull).toList();
            Instant started = turnStarted(frame);
            Instant ended = turnEnded(frame);
            views.add(new DshTrajectoryResponse.Turn(turn, started, ended, betweenMs(started, ended), records));
        }
        return new DshTrajectoryResponse(p.stats, p.usage, p.turns.size(), fromTurn, turnLimit, p.more(page), views);
    }

    public DshTrajectoryRecordDetailResponse recordDetail(DshArchiveReader.ParsedSession parsed, String recordId) {
        long seq = parseRecordSeq(recordId);
        DshEvent target = parsed.events().stream().filter(e -> e.seq() == seq).findFirst().orElse(null);
        if (target == null) return null;
        Projection p = new Projection(parsed.events());
        var record = trajectoryRecord(target, p);
        if (record == null) return null;
        String type = target.type();
        JsonNode opts = p.options.get(p.positions.get(seq));
        return new DshTrajectoryRecordDetailResponse(
                record,
                "assistant/message".equals(type) ? assistantDetail(target, p) : null,
                "tool/call".equals(type) ? toolCallDetail(target, p.results.get(text(target.data(), "callId"))) : null,
                "system".equals(record.type()) ? systemPromptDetail(target, p) : null,
                new DshTrajectoryRecordDetailResponse.Options(opts != null, redactor.redact(opts)),
                new DshTrajectoryRecordDetailResponse.Raw(seq, type, target.time(), redactor.redact(target.raw())));
    }

    public List<DshEventItemResponse> eventItems(DshArchiveReader.ParsedSession parsed,
                                                 String type, int page, int size) {
        Projection p = new Projection(parsed.events());
        return parsed.events().stream()
                .filter(event -> type == null || type.equals(event.type()))
                .sorted(Comparator.comparingLong(DshEvent::seq))
                .skip((long) page * size)
                .limit(size)
                .map(event -> {
                    Step position = p.positions.get(event.seq());
                    return new DshEventItemResponse(
                            event.seq(), event.type(), event.time(), lane(event.type()),
                            turnOf(position, event.data()),
                            stepOf(position, event.data()),
                            preview(redactor.redact(event.data()), PREVIEW_LIMIT));
                })
                .toList();
    }

    public DshEventStreamResponse eventStream(DshArchiveReader.ParsedSession parsed) {
        return new DshEventStreamResponse(parsed.events().stream()
                .sorted(Comparator.comparingLong(DshEvent::seq))
                .map(event -> new DshEventStreamResponse.DshSessionEvent(
                        event.seq(), redactor.redact(event.type()), event.time(), redactor.redact(event.data()),
                        surfaceOperation(event.raw())))
                .toList(), parsed.attachments(), parsed.attachmentsMissing());
    }

    // The wire field is a string. Retain only positional metadata for replacements.
    private String surfaceOperation(JsonNode raw) {
        JsonNode op = raw == null ? null : raw.get("surfaceOp");
        if (op == null || op.isNull()) return null;
        if (op.isTextual()) return redactor.redact(op.asText());
        if (!op.path("startSeq").isIntegralNumber() || !op.path("endSeq").isIntegralNumber()) return null;
        return "{\"startSeq\":" + op.get("startSeq") + ",\"endSeq\":" + op.get("endSeq") + "}";
    }

    public long eventCount(DshArchiveReader.ParsedSession parsed, String type) {
        return parsed.events().stream()
                .filter(event -> type == null || type.equals(event.type()))
                .count();
    }

    public DshEventDetailResponse eventDetail(DshArchiveReader.ParsedSession parsed, long seq) {
        DshEvent target = parsed.events().stream()
                .filter(event -> event.seq() == seq)
                .findFirst()
                .orElse(null);
        if (target == null) return null;
        Step position = new Projection(parsed.events()).positions.get(seq);
        return new DshEventDetailResponse(
                target.seq(), target.type(), target.time(), lane(target.type()),
                turnOf(position, target.data()),
                stepOf(position, target.data()),
                true, redactor.redact(target.raw()));
    }

    // ---------- 对话投影 ----------

    private DshConversationResponse.Turn conversationTurn(
            int turn,
            List<DshEvent> frame,
            Projection p) {
        List<DshEvent> messages = frame.stream().filter(e -> "user/message".equals(e.type())).toList();
        DshConversationResponse.Trigger trigger = null;
        DshConversationResponse.UserMessage userMessage = null;
        if (!messages.isEmpty()) {
            DshEvent first = messages.get(0);
            String source = text(first.data().path("source"), "kind");
            String kind = triggerKind(source);
            trigger = new DshConversationResponse.Trigger(kind, triggerLabel(kind), source, first.seq(), first.time(),
                    redactor.redact(messageText(first.data())));
            DshEvent question = messages.stream()
                    .filter(e -> "user".equals(text(e.data().path("source"), "kind"))).findFirst().orElse(first);
            userMessage = new DshConversationResponse.UserMessage(question.seq(), question.time(),
                    redactor.redact(messageText(question.data())), attachmentsOf(question.data()));
        }
        Instant started = turnStarted(frame);
        Instant ended = turnEnded(frame);
        DshConversationResponse.Process process = processOf(frame, p.results, betweenMs(started, ended));
        List<DshConversationResponse.AssistantMessage> assistantMessages = new ArrayList<>();
        for (DshEvent event : frame) {
            if (!"assistant/message".equals(event.type())) continue;
            Step key = p.positions.get(event.seq());
            JsonNode data = event.data();
            Instant start = p.starts.get(key);
            Instant first = p.firstTokens.get(key);
            boolean hasUsage = data.hasNonNull("usage");
            assistantMessages.add(new DshConversationResponse.AssistantMessage(
                    event.seq(), event.time(), key.step() < 0 ? null : key.step(),
                    data.path("interrupted").asBoolean(false) ? "interrupted" : "completed",
                    routeOf(data.path("message").path("source")),
                    betweenMs(start, event.time()), betweenMs(start, first),
                    hasUsage ? betweenMs(first, event.time()) : null,
                    hasUsage ? usageOf(data.path("usage")) : null,
                    contentOf(data.path("message").path("content"), p)));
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

    private Instant turnStarted(List<DshEvent> frame) {
        for (DshEvent event : frame) {
            if ("turn/start".equals(event.type()) && event.time() != null) return event.time();
        }
        return frame.stream().map(DshEvent::time)
                .filter(java.util.Objects::nonNull).min(Comparator.naturalOrder()).orElse(null);
    }

    private Instant turnEnded(List<DshEvent> frame) {
        Instant ended = null;
        for (DshEvent event : frame) {
            if ("turn/end".equals(event.type()) && event.time() != null) ended = event.time();
        }
        if (ended != null) return ended;
        return frame.stream().map(DshEvent::time)
                .filter(java.util.Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
    }

    private static final class ProcessAccumulator {
        private final String kind;
        private final String label;
        private final Set<String> targets = new LinkedHashSet<>();
        private int count;
        private String status = "OK";
        private boolean hasDuration;
        private long durationMs;

        private ProcessAccumulator(String kind, String label) {
            this.kind = kind;
            this.label = label;
        }

        private void add(String target, String result, Long duration) {
            count++;
            if (target != null && !target.isBlank()) targets.add(target);
            if ("FAILED".equals(result)) status = "FAILED";
            if (duration != null) {
                durationMs += duration;
                hasDuration = true;
            }
        }

        private DshConversationResponse.ProcessItem view() {
            String target = null;
            if (targets.size() == 1) {
                target = targets.iterator().next();
            } else if (targets.size() > 1) {
                target = targets.iterator().next() + " 等 " + targets.size() + " 处";
            }
            return new DshConversationResponse.ProcessItem(kind, label, count, status, target,
                    hasDuration ? durationMs : null);
        }
    }

    // 与 DSH stepProcess 一致：按动作类别聚合，多目标折叠为「首项 等 N 处」。
    private DshConversationResponse.Process processOf(
            List<DshEvent> frame,
            Map<String, DshEvent> toolResults,
            Long durationMs) {
        Map<String, ProcessAccumulator> items = new LinkedHashMap<>();
        for (DshEvent event : frame) {
            if ("assistant/message".equals(event.type())) {
                JsonNode content = event.data().path("message").path("content");
                if (content.isArray()) {
                    for (JsonNode part : content) {
                        if ("reasoning".equals(blockType(part))) {
                            items.computeIfAbsent("thinking", k -> new ProcessAccumulator("thinking", "已完成分析"))
                                    .add(null, null, null);
                            break;
                        }
                    }
                }
            } else if ("tool/call".equals(event.type())) {
                String name = text(event.data(), "name");
                KindLabel mapped = toolKind(name);
                JsonNode arguments = argumentsNode(event.data());
                String target = redactor.redact(toolTarget(name, arguments));
                String rawTarget = text(event.data(), "target");
                if (target.isBlank() && rawTarget != null) target = redactor.redact(rawTarget);
                DshEvent result = toolResults.get(text(event.data(), "callId"));
                String status = result == null ? null : (isError(result) ? "FAILED" : "OK");
                Long toolDuration = result == null || result.time() == null || event.time() == null
                        ? null : Math.max(0, result.time().toEpochMilli() - event.time().toEpochMilli());
                items.computeIfAbsent(mapped.kind(), k -> new ProcessAccumulator(mapped.kind(), mapped.label()))
                        .add(target, status, toolDuration);
            }
        }
        return new DshConversationResponse.Process(
                items.values().stream().map(ProcessAccumulator::view).toList(), durationMs == null ? 0 : durationMs);
    }

    private String blockType(JsonNode part) {
        return text(part, part.hasNonNull("type") ? "type" : "kind");
    }

    private List<DshConversationResponse.Content> contentOf(JsonNode content, Projection p) {
        List<DshConversationResponse.Content> parts = new ArrayList<>();
        if (!content.isArray()) return parts;
        for (JsonNode part : content) {
            String kind = blockType(part);
            if ("reasoning".equals(kind) || "text".equals(kind)) {
                parts.add(new DshConversationResponse.TextContent(kind, redactor.redact(text(part, "text"))));
            } else if ("tool-call".equals(kind)) {
                String id = text(part, part.hasNonNull("callId") ? "callId" : "id");
                DshEvent call = p.calls.get(id);
                DshEvent result = p.results.get(id);
                Instant started = call == null ? instant(part.get("time")) : call.time();
                JsonNode args = part.hasNonNull("arguments") || call == null
                        ? part.get("arguments") : call.data().get("arguments");
                parts.add(new DshConversationResponse.ToolCallContent(
                        "tool-call", id, redactor.redact(text(part, "name")),
                        redactArguments(args),
                        result == null ? null : (isError(result) ? "FAILED" : "OK"),
                        result == null ? null : betweenMs(started, result.time()),
                        result == null ? null : resultText(result, PREVIEW_LIMIT),
                        result == null ? null : result.seq(),
                        result == null ? null : errorPreview(result, PREVIEW_LIMIT)));
            }
        }
        return List.copyOf(parts);
    }

    // ---------- 轨迹投影 ----------

    private DshTrajectoryResponse.Record trajectoryRecord(DshEvent event, Projection p) {
        Step key = p.positions.get(event.seq());
        if (key == null) return null;
        JsonNode data = event.data();
        String label;
        String preview = null;
        String recordType;
        String status = "completed";
        DshUsageResponse usage = null;
        DshConversationResponse.Route model = null;
        DshTrajectoryResponse.ToolInfo tool = null;
        JsonNode messageSource = null;
        String argumentsPreview = null;
        String resultPreview = null;
        Instant started = event.time();
        Integer request = null;
        Long duration = null;
        Long ttft = null;
        Long decode = null;
        List<Long> seqs = List.of(event.seq());

        switch (event.type() == null ? "" : event.type()) {
            case "system/message", "request/header" -> {
                if (p.mergedHeaders.contains(event.seq())) return null;
                recordType = "system";
                label = p.systemUpdates.contains(event.seq()) ? "系统提示词更新" : "系统提示词";
                preview = excerpt(systemPromptDetail(event, p).text(), PREVIEW_LIMIT);
            }
            case "user/message" -> {
                String sourceKind = text(data.path("source"), "kind");
                if ("user".equals(sourceKind)) {
                    recordType = "user";
                    label = p.followUpUsers.contains(event.seq()) ? "用户追加消息" : "用户消息";
                } else {
                    recordType = "context";
                    label = contextLabel(sourceKind, data);
                }
                preview = excerpt(messageText(data), PREVIEW_LIMIT);
                messageSource = redactor.redact(data.get("source"));
            }
            case "compaction/summary", "compaction/start", "compaction/end" -> {
                recordType = "compacted";
                label = "上下文压缩";
                preview = preview(redactor.redact(data), PREVIEW_LIMIT);
            }
            case "assistant/message" -> {
                recordType = "assistant";
                label = "助手消息";
                request = p.requestBySeq.getOrDefault(event.seq(), p.requests.get(key));
                started = p.starts.get(key);
                duration = betweenMs(started, event.time());
                ttft = betweenMs(started, p.firstTokens.get(key));
                boolean hasUsage = data.hasNonNull("usage");
                decode = hasUsage ? betweenMs(p.firstTokens.get(key), event.time()) : null;
                JsonNode message = data.path("message");
                preview = excerpt(messageText(message), PREVIEW_LIMIT);
                if (preview == null || preview.isBlank()) {
                    for (JsonNode part : message.path("content")) {
                        if ("reasoning".equals(blockType(part))) {
                            preview = excerpt(text(part, "text"), PREVIEW_LIMIT);
                            break;
                        }
                        if ("tool-call".equals(blockType(part))) preview = excerpt(text(part, "name"), PREVIEW_LIMIT);
                    }
                }
                usage = hasUsage ? usageOf(data.path("usage")) : null;
                model = routeOf(message.path("source"));
                if (data.path("interrupted").asBoolean(false)) status = "failed";
            }
            case "tool/call" -> {
                recordType = "tool";
                request = p.requests.get(key);
                String rawName = text(data, "name");
                String name = rawName == null ? null : redactor.redact(rawName);
                String id = text(data, "callId");
                label = name == null ? "工具" : name;
                argumentsPreview = previewText(redactArguments(data.get("arguments")), PREVIEW_LIMIT);
                String target = redactor.redact(toolTarget(rawName, argumentsNode(data)));
                String rawTarget = text(data, "target");
                if (target.isBlank() && rawTarget != null) target = redactor.redact(rawTarget);
                DshEvent result = p.results.get(id);
                if (result != null) {
                    status = isError(result) ? "failed" : "completed";
                    resultPreview = resultText(result, PREVIEW_LIMIT);
                    duration = betweenMs(started, result.time());
                    seqs = List.of(event.seq(), result.seq());
                } else {
                    status = "waiting";
                }
                preview = excerpt(target, PREVIEW_LIMIT);
                tool = new DshTrajectoryResponse.ToolInfo(name, id, target, "failed".equals(status));
            }
            default -> { return null; }
        }
        return new DshTrajectoryResponse.Record(
                "e-" + event.seq(), recordType, key.turn(), key.step() < 0 ? null : key.step(), request,
                status, label, preview, started, duration, ttft, decode, messageSource, argumentsPreview,
                resultPreview, usage, model, tool, seqs);
    }

    private DshTrajectoryRecordDetailResponse.Assistant assistantDetail(
            DshEvent event, Projection p) {
        JsonNode content = event.data().path("message").path("content");
        StringBuilder reasoning = new StringBuilder();
        StringBuilder text = new StringBuilder();
        List<DshConversationResponse.ToolCallContent> calls = new ArrayList<>();
        if (content.isArray()) {
            for (JsonNode part : content) {
                String kind = blockType(part);
                if ("reasoning".equals(kind)) {
                    reasoning.append(redactor.redact(text(part, "text")));
                } else if ("text".equals(kind)) {
                    text.append(redactor.redact(text(part, "text")));
                }
            }
        }
        calls.addAll(contentOf(content, p).stream()
                .filter(DshConversationResponse.ToolCallContent.class::isInstance)
                .map(DshConversationResponse.ToolCallContent.class::cast).toList());
        return new DshTrajectoryRecordDetailResponse.Assistant(
                reasoning.toString(), text.toString(), List.copyOf(calls));
    }

    private DshTrajectoryRecordDetailResponse.ToolCall toolCallDetail(
            DshEvent call,
            DshEvent result) {
        JsonNode schema = call.data().get("schema");
        return new DshTrajectoryRecordDetailResponse.ToolCall(
                redactor.redact(argumentsNode(call.data())),
                schema != null && !schema.isNull() && !schema.isMissingNode(),
                result == null ? null : resultText(result, 4096),
                result == null ? null : errorPreview(result, 4096));
    }

    private DshTrajectoryRecordDetailResponse.SystemPrompt systemPromptDetail(DshEvent event, Projection p) {
        JsonNode data = event.data();
        JsonNode header = p.headers.getOrDefault(event.seq(), data.has("header") ? data.path("header") : data);
        List<String> names = new ArrayList<>();
        for (JsonNode tool : header.path("tools")) {
            String name = tool.isTextual() ? tool.asText() : text(tool, "name");
            if (name != null) names.add(redactor.redact(name));
        }
        String prompt = messageText(data.path("message"));
        if (prompt.isBlank()) prompt = text(header, "systemPrompt");
        return new DshTrajectoryRecordDetailResponse.SystemPrompt(redactor.redact(prompt), List.copyOf(names));
    }

    private String resultText(DshEvent result, int limit) {
        String value = messageText(result.data().path("message"));
        if (value.isBlank()) value = rawError(result);
        return value == null ? null : excerpt(value, limit);
    }

    private String rawError(DshEvent result) {
        JsonNode error = result.data().get("error");
        if (error == null || error.isNull()) return null;
        return error.isTextual() ? error.asText() : error.toString();
    }

    private String errorPreview(DshEvent result, int limit) {
        String value = rawError(result);
        return value == null ? null : excerpt(value, limit);
    }

    private String excerpt(String value, int limit) {
        if (value == null) return null;
        String safe = redactor.redact(value);
        return safe.length() <= limit ? safe : safe.substring(0, limit) + "…";
    }

    private DshUsageResponse sumUsage(List<DshEvent> events) {
        DshUsageResponse total = new DshUsageResponse(0, 0, 0, 0, 0, 0);
        for (DshEvent event : events) {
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

    private Instant firstTokenTime(JsonNode data, Instant fallback) {
        JsonNode stream = data.path("stream");
        if (stream.isArray()) {
            // v4 中第一个片段位于 time0，dt[i] 是第 i 到 i+1 个片段的间隔。
            for (JsonNode chunk : stream) {
                Long time = longValue(chunk, "time0", null);
                JsonNode parts = chunk.has("texts") ? chunk.path("texts") : chunk.path("args");
                if (time == null || !parts.isArray()) continue;
                for (int i = 0; i < parts.size(); i++) {
                    if (i > 0) time += chunk.path("dt").path(i - 1).asLong(0);
                    if (!parts.path(i).asText("").isEmpty()) return epochMilli(time);
                }
            }
        } else if (stream.isObject()) {
            Long time = longValue(stream, "time0", fallback == null ? null : fallback.toEpochMilli());
            if (time != null) {
                for (JsonNode delta : stream.path("dt")) {
                    if (delta.isNumber() && delta.asLong() > 0) return epochMilli(time + delta.asLong());
                }
            }
        }
        return null;
    }

    private Instant epochMilli(Long millis) {
        if (millis == null) return null;
        try {
            return Instant.ofEpochMilli(millis);
        } catch (RuntimeException e) {
            return null;
        }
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
                String kind = blockType(part);
                if (!"image".equals(kind) && !"attachment".equals(kind)) continue;
                JsonNode meta = part.path("attachment").isObject() ? part.path("attachment") : part;
                items.add(new DshConversationResponse.Attachment(
                        redactor.redact(text(meta, "name")),
                        text(meta, "mediaType"),
                        Math.max(0, longValue(meta, "bytes", longValue(meta, "sizeBytes", 0L)))));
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
            String kind = blockType(part);
            if ("image".equals(kind) || "attachment".equals(kind)) {
                if (!builder.isEmpty()) builder.append('\n');
                builder.append("[图片]");
                continue;
            }
            if (kind != null && !"text".equals(kind)) continue;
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
        return previewText(raw, limit);
    }

    private String previewText(String raw, int limit) {
        if (raw == null) return null;
        String collapsed = raw.replaceAll("\\s+", " ").trim();
        return collapsed.length() <= limit ? collapsed : collapsed.substring(0, limit) + "…";
    }

    private String triggerKind(String source) {
        if (source == null) return "other";
        return switch (source) {
            case "tool-jobs" -> "job";
            case "subagent-settled" -> "subagent";
            case "goal", "schedule", "webhook", "plugin", "user" -> source;
            default -> "other";
        };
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
            case "job" -> "后台任务状态更新";
            case "webhook" -> "Webhook";
            case "plugin" -> "插件";
            default -> "其他触发";
        };
    }

    private String contextLabel(String sourceKind, JsonNode data) {
        if (sourceKind == null) return "上下文";
        return switch (sourceKind) {
            case "runtime-context" -> "运行环境上下文";
            case "skill-catalog" -> "技能目录";
            case "time-context" -> "时间上下文";
            case "agent-instructions" -> {
                String path = null;
                for (JsonNode change : data.path("source").path("changes")) {
                    path = text(change, "path");
                    if (path != null) break;
                }
                yield "智能体指令" + (path == null ? "" : " · " + path);
            }
            case "skill-invocation" -> {
                String name = text(data.path("source"), "name");
                yield "技能调用" + (name == null ? "" : " · " + name);
            }
            case "subagent-settled" -> "子智能体完成通知";
            case "agent-message" -> "智能体消息";
            case "model-selection" -> "模型选择";
            case "tool-jobs" -> "后台任务通知";
            case "user-approval" -> "审批策略通知";
            default -> "上下文";
        };
    }

    private KindLabel toolKind(String name) {
        if (name == null) {
            return new KindLabel("tools", "已调用工具");
        }
        return switch (name) {
            case "read", "read_file" -> new KindLabel("read", "已读取文件");
            case "read_image" -> new KindLabel("readImage", "已读取图片");
            case "grep", "glob", "search" -> new KindLabel("search", "已搜索代码");
            case "write", "write_file" -> new KindLabel("write", "已写入文件");
            case "edit", "edit_file", "apply_patch" -> new KindLabel("edit", "修改了文件");
            case "pwsh", "bash", "exec_command" -> new KindLabel("commands", "执行了命令");
            case "run_code" -> new KindLabel("code", "运行了代码");
            case "web_search" -> new KindLabel("webSearch", "已搜索网页");
            case "web_fetch" -> new KindLabel("webFetch", "已访问网页");
            case "subagent" -> new KindLabel("subagents", "已协调子智能体");
            case "todo_write" -> new KindLabel("plan", "更新了计划");
            case "ask_user_question" -> new KindLabel("questions", "向用户提出了问题");
            default -> {
                if (name.endsWith("_inspect")) yield new KindLabel("search", "已搜索代码");
                if (name.startsWith("terminal_")) yield new KindLabel("commands", "执行了命令");
                if (name.startsWith("subagent_")) yield new KindLabel("subagents", "已协调子智能体");
                yield new KindLabel("tools", "已调用工具");
            }
        };
    }

    private record KindLabel(String kind, String label) {}

    private JsonNode argumentsNode(JsonNode data) {
        if (data == null) return null;
        JsonNode arguments = data.get("arguments");
        if (arguments == null || arguments.isNull()) return null;
        if (!arguments.isTextual()) return arguments;
        String raw = arguments.asText();
        if (raw.isBlank()) return null;
        try {
            JsonNode parsed = JSON.readTree(raw);
            return parsed == null || parsed.isNull() || parsed.isMissingNode() ? arguments : parsed;
        } catch (Exception ignored) {
            return arguments;
        }
    }

    private String redactArguments(JsonNode arguments) {
        if (arguments == null || arguments.isNull()) return null;
        if (!arguments.isTextual()) return redactor.redact(arguments).toString();
        String raw = arguments.asText();
        try {
            JsonNode parsed = JSON.readTree(raw);
            if (parsed != null && (parsed.isObject() || parsed.isArray())) {
                return redactor.redact(parsed).toString();
            }
        } catch (Exception ignored) {
            // 非 JSON 参数按文本脱敏
        }
        return redactor.redact(raw);
    }

    /** 对齐 DSH stepProcess / 原型 toolTarget：从参数推导动作摘要目标。 */
    private String toolTarget(String name, JsonNode arguments) {
        if (name == null) return "";
        JsonNode args = arguments != null && arguments.isObject() ? arguments : JSON.createObjectNode();
        switch (name) {
            case "read", "read_file", "read_image", "write", "write_file", "edit", "edit_file" -> {
                String path = text(args, "file_path");
                JsonNode offset = args.get("offset");
                return (path == null ? "" : path) + (offset != null && !offset.isNull() ? ":" + offset.asText() : "");
            }
            case "grep", "glob" -> {
                String pattern = text(args, "pattern");
                String path = text(args, "path");
                String include = text(args, "include");
                return (pattern == null ? "" : pattern)
                        + (path != null && !path.isBlank() ? " · " + path : "")
                        + (include != null && !include.isBlank() ? " · " + include : "");
            }
            case "pwsh", "bash", "exec_command" -> {
                return oneLine(text(args, "command"), 140);
            }
            case "apply_patch" -> {
                Matcher matcher = PATCH_FILE.matcher(text(args, "input") == null ? "" : text(args, "input"));
                return matcher.find() ? matcher.group(1) : "补丁";
            }
            case "subagent" -> {
                String description = text(args, "description");
                if (description != null && !description.isBlank()) return description;
                String name2 = text(args, "name");
                if (name2 != null && !name2.isBlank()) return name2;
                return oneLine(text(args, "prompt"), 90);
            }
            case "ask_user_question" -> {
                JsonNode first = args.path("questions").path(0);
                String question = text(first, "question");
                return question == null ? "" : oneLine(question, 110);
            }
            case "todo_write" -> {
                return args.path("todos").isArray() ? args.path("todos").size() + " 项待办" : "0 项待办";
            }
            case "web_search" -> {
                if (args.path("queries").isArray()) {
                    List<String> queries = new ArrayList<>();
                    for (JsonNode query : args.path("queries")) queries.add(query.asText());
                    return String.join(" ", queries);
                }
                return text(args, "query") == null ? "" : text(args, "query");
            }
            case "web_fetch" -> {
                return text(args, "url") == null ? "" : text(args, "url");
            }
            case "skill" -> {
                return text(args, "name") == null ? "" : text(args, "name");
            }
            case "job_output", "job_kill" -> {
                return text(args, "job_id") == null ? "" : text(args, "job_id");
            }
            case "send_message" -> {
                return text(args, "agent") == null ? "" : text(args, "agent");
            }
            case "present" -> {
                return args.path("files").isArray() ? args.path("files").size() + " 个文件" : "0 个文件";
            }
            default -> {
                for (String key : TARGET_KEYS) {
                    String value = text(args, key);
                    if (value != null && !value.isEmpty()) return value;
                }
                List<String> parts = new ArrayList<>();
                args.fieldNames().forEachRemaining(field -> {
                    if (parts.size() >= 2) return;
                    JsonNode value = args.get(field);
                    parts.add(field + "=" + (value.isTextual() ? value.asText() : value.toString()));
                });
                return parts.isEmpty() ? "" : String.join(" ", parts);
            }
        }
    }

    private String oneLine(String text, int limit) {
        if (text == null) return "";
        String collapsed = text.replaceAll("\\s+", " ").trim();
        return collapsed.length() <= limit ? collapsed : collapsed.substring(0, limit) + "…";
    }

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

    private boolean isError(DshEvent result) {
        JsonNode message = result.data().path("message");
        JsonNode error = result.data().get("error");
        return message.path("isError").asBoolean(false) || (error != null && !error.isNull());
    }

    private String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private Integer turnOf(Step position, JsonNode data) {
        if (position != null) return position.turn();
        return intValue(data, "turn");
    }

    private Integer stepOf(Step position, JsonNode data) {
        if (position != null && position.step() >= 0) return position.step();
        return intValue(data, "step");
    }

    private Integer intValue(JsonNode node, String field) {
        if (node == null || !node.isObject()) return null;
        JsonNode value = node.get(field);
        if (value == null || !value.isNumber()) return null;
        long number = value.asLong();
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) return null;
        return (int) number;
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
            return node.isNumber() ? epochMilli(node.asLong()) : Instant.parse(node.asText());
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
