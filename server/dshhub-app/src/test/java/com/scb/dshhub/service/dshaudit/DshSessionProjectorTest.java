package com.scb.dshhub.service.dshaudit;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.dto.dshaudit.DshConversationResponse;
import com.scb.dshhub.dto.dshaudit.DshSessionStatsResponse;
import com.scb.dshhub.dto.dshaudit.DshTrajectoryRecordDetailResponse;
import com.scb.dshhub.dto.dshaudit.DshTrajectoryResponse;
import com.scb.dshhub.dto.dshaudit.DshUsageResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DshSessionProjectorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final DshSessionProjector projector = new DshSessionProjector(new DshAuditRedactor());

    @Test
    void projectsDshStatsAndFourBucketUsage() {
        DshArchiveReader.ParsedSession parsed = sample();
        DshSessionStatsResponse stats = projector.stats(parsed);
        assertThat(stats.turns()).isEqualTo(1);
        assertThat(stats.steps()).isEqualTo(1);
        assertThat(stats.llmMs()).isEqualTo(400);
        assertThat(stats.toolMs()).isEqualTo(100);
        assertThat(stats.ttftMs()).isEqualTo(220);
        assertThat(stats.ttftSteps()).isEqualTo(1);
        assertThat(stats.decodeMs()).isEqualTo(180);
        assertThat(stats.decodeTokens()).isEqualTo(50);

        DshUsageResponse usage = projector.usage(parsed);
        assertThat(usage.uncachedInputTokens()).isEqualTo(100);
        assertThat(usage.outputTokens()).isEqualTo(50);
        assertThat(usage.cacheReadTokens()).isEqualTo(20);
        assertThat(usage.cacheWriteTokens()).isEqualTo(10);
        assertThat(usage.reasoningTokens()).isEqualTo(15);
        assertThat(usage.totalTokens()).isEqualTo(180);
    }

    @Test
    void projectsConversationWithRedactedContentAndProcess() {
        DshConversationResponse response = projector.conversation(sample(), 0, 20);
        assertThat(response.totalTurns()).isEqualTo(1);
        assertThat(response.turns()).hasSize(1);
        DshConversationResponse.Turn turn = response.turns().get(0);
        assertThat(turn.endReason()).isEqualTo("completed");
        assertThat(turn.trigger().label()).isEqualTo("收到执行请求");
        assertThat(turn.userMessage().text()).isEqualTo("帮我读文件");
        assertThat(turn.process().items()).extracting(DshConversationResponse.ProcessItem::kind)
                .contains("thinking", "read");
        assertThat(turn.assistantMessages()).hasSize(1);
        DshConversationResponse.AssistantMessage assistant = turn.assistantMessages().get(0);
        assertThat(assistant.model().model()).isEqualTo("gpt");
        assertThat(assistant.content()).anySatisfy(part -> {
            assertThat(part).isInstanceOf(DshConversationResponse.TextContent.class);
            assertThat(((DshConversationResponse.TextContent) part).text())
                    .contains(DshAuditRedactor.MASK).doesNotContain("secret123");
        });
        assertThat(turn.routes()).contains(new DshConversationResponse.Route("openai", "gpt"));
        assertThat(turn.cacheHitPercent()).isEqualTo(15.4);
    }

    @Test
    void projectsTrajectoryRecordDetailAndPassesUnknownEventsThrough() {
        DshArchiveReader.ParsedSession parsed = sample();
        DshTrajectoryResponse trajectory = projector.trajectory(parsed, 0, 20);
        assertThat(trajectory.turns()).hasSize(1);
        assertThat(trajectory.turns().get(0).records())
                .extracting(DshTrajectoryResponse.Record::type)
                .contains("user", "assistant", "tool");

        DshTrajectoryRecordDetailResponse detail = projector.recordDetail(parsed, "e-5");
        assertThat(detail.assistant().text()).contains(DshAuditRedactor.MASK).doesNotContain("secret123");
        assertThat(detail.options().recorded()).isFalse();
        assertThat(detail.raw().payload().path("type").asText()).isEqualTo("assistant/message");

        assertThat(projector.eventItems(parsed, "unknown/future-event", 0, 50)).hasSize(1);
        var stream = projector.eventStream(parsed).events();
        assertThat(stream).hasSize(parsed.events().size());
        assertThat(stream.stream().map(e -> e.seq()).toList()).isSorted();
        assertThat(stream.stream().filter(e -> e.seq() == 11).findFirst().orElseThrow().data().toString())
                .contains(DshAuditRedactor.MASK).doesNotContain("tok123");
        assertThat(parsed.events().stream().filter(e -> e.seq() == 11).findFirst().orElseThrow()
                .data().toString()).contains("tok123");
        assertThat(projector.eventDetail(parsed, 11).payload().toString())
                .contains(DshAuditRedactor.MASK).doesNotContain("tok123");
        assertThat(projector.recordDetail(parsed, "e-9999")).isNull();
    }

    @Test
    void foldsV4FramesWithoutMutatingTheArchiveOrLosingRequestContext() {
        List<DshArchiveReader.DshEvent> events = List.of(
                event(1, "turn/start", 100, "{\"turn\":1}"),
                event(2, "step/start", 120, "{\"turn\":1,\"step\":1}"),
                event(3, "system/message", 122, """
                        {"turn":1,"step":1,"message":{"content":[{"type":"text","text":"System Bearer secret123"}]}}
                        """),
                event(4, "user/message", 123, """
                        {"source":{"kind":"user"},"content":[{"type":"text","text":"question"}]}
                        """),
                event(5, "user/message", 124, """
                        {"source":{"kind":"runtime-context"},"content":[{"type":"text","text":"context"}]}
                        """),
                event(6, "request/header", 125, """
                        {"header":{"tools":[{"name":"read_file"}],"options":{"model":"m","apiKey":"secret123"}}}
                        """),
                event(7, "assistant/message", 220, """
                        {"turn":1,"step":1,"usage":{"inputTokens":10,"outputTokens":4},
                         "stream":[{"type":"chunk","time":121},{"type":"reasoning-chunks","time0":130,
                                    "texts":["","","first"],"dt":[2,3]}],
                         "message":{"content":[{"type":"reasoning","text":"a"},{"type":"reasoning","text":"b"},
                         {"type":"text","text":"answer"},{"type":"tool-call","id":"call","name":"read_file",
                         "arguments":{"file":"a","password":"secret123"}}]}}
                        """),
                event(8, "tool/call", 225, """
                        {"turn":1,"step":1,"name":"read_file","callId":"call","arguments":{"file":"a"}}
                        """),
                event(9, "tool/result", 250, """
                        {"turn":1,"step":1,"message":{"toolCallId":"call","isError":false,
                         "content":[{"type":"text","text":"file content"}]}}
                        """),
                event(10, "step/end", 251, "{\"turn\":1,\"step\":1}"),
                event(11, "turn/end", 253, "{\"turn\":1}"),
                event(12, "user/message", 260, "{\"content\":[]}"),
                event(13, "turn/start", 300, "{\"turn\":5}"),
                event(14, "step/start", 320, "{\"turn\":5,\"step\":1}"),
                event(15, "assistant/message", 420, """
                        {"turn":5,"step":1,"stream":[{"type":"tool-call-chunks","time0":360,"args":["x"]}],
                         "usage":{"outputTokens":5},"message":{"content":[{"type":"text","text":"second"}]}}
                        """),
                event(16, "step/end", 425, "{\"turn\":5,\"step\":1}"));
        var parsed = new DshArchiveReader.ParsedSession("key", json("{}"), events, "session", Instant.EPOCH);
        var conversation = projector.conversation(parsed, 1, 1);
        assertThat(conversation.hasMore()).isTrue();
        assertThat(conversation.stats()).isEqualTo(new DshSessionStatsResponse(2, 2, 200, 25, 55, 2, 145, 9));
        var turn = conversation.turns().get(0);
        assertThat(turn.userMessage().text()).isEqualTo("question");
        assertThat(turn.process().items().get(0).count()).isEqualTo(1);
        var message = turn.assistantMessages().get(0);
        assertThat(message.ttftMs()).isEqualTo(15);
        assertThat(message.decodeMs()).isEqualTo(85);
        var call = (DshConversationResponse.ToolCallContent) message.content().get(3);
        assertThat(call.callId()).isEqualTo("call");
        assertThat(call.arguments()).contains("file").doesNotContain("secret123");
        assertThat(call.durationMs()).isEqualTo(25);
        assertThat(call.resultPreview()).isEqualTo("file content");

        var trajectory = projector.trajectory(parsed, 1, 1);
        assertThat(trajectory.hasMore()).isTrue();
        var rows = trajectory.turns().get(0).records();
        assertThat(rows).extracting(DshTrajectoryResponse.Record::type)
                .containsExactly("system", "user", "context", "assistant", "tool");
        assertThat(rows.get(1).preview()).isEqualTo("question");
        assertThat(rows.get(2).turn()).isEqualTo(1);
        assertThat(rows.get(3).preview()).isEqualTo("answer");
        assertThat(rows.get(4).requestNumber()).isEqualTo(1);
        assertThat(rows.get(4).frameSeqs()).containsExactly(8L, 9L);
        assertThat(rows.get(4).durationMs()).isEqualTo(25);
        var system = projector.recordDetail(parsed, "e-3").systemPrompt();
        assertThat(system.text()).contains(DshAuditRedactor.MASK).doesNotContain("secret123");
        assertThat(system.tools()).containsExactly("read_file");
        var detail = projector.recordDetail(parsed, "e-7");
        assertThat(detail.record()).isEqualTo(rows.get(3));
        assertThat(detail.assistant().reasoning()).isEqualTo("ab");
        assertThat(detail.assistant().toolCalls()).containsExactly(call);
        assertThat(detail.options().recorded()).isTrue();
        assertThat(detail.options().value().toString()).contains("model").doesNotContain("secret123");
        assertThat(projector.recordDetail(parsed, "e-12")).isNull();

        var next = projector.trajectory(parsed, 5, 1);
        assertThat(next.hasMore()).isFalse();
        var second = projector.recordDetail(parsed, "e-15");
        assertThat(second.record()).isEqualTo(next.turns().get(0).records().get(0));
        assertThat(second.record().requestNumber()).isEqualTo(2);
        assertThat(second.options().recorded()).isFalse();
        assertThat(events.get(3).data().has("turn")).isFalse();
    }

    @Test
    void keepsTurnBoundsFollowUpLabelsAndMissingUsageAligned() {
        List<DshArchiveReader.DshEvent> events = List.of(
                event(1, "turn/start", 100, "{\"turn\":1}"),
                event(2, "step/start", 120, "{\"turn\":1,\"step\":1}"),
                event(3, "user/message", 125, """
                        {"source":{"kind":"tool-jobs"},"content":[{"type":"text","text":"job done"}]}
                        """),
                event(4, "user/message", 130, """
                        {"source":{"kind":"user"},"content":[{"type":"text","text":"follow up"}]}
                        """),
                event(5, "assistant/message", 140, """
                        {"turn":1,"step":1,"message":{"content":[{"type":"text","text":"reply"}]}}
                        """),
                event(6, "step/end", 150, "{\"turn\":1,\"step\":1}"),
                event(7, "turn/end", 160, "{\"turn\":1,\"reason\":{\"kind\":\"completed\"}}"),
                event(8, "turn/start", 200, "{\"turn\":2}"),
                event(9, "step/start", 210, "{\"turn\":2,\"step\":1}"),
                event(10, "workspace/changes", 220, "{\"turn\":1}"),
                event(11, "assistant/message", 230, """
                        {"turn":2,"step":1,"usage":{"outputTokens":5},
                         "message":{"content":[{"type":"text","text":"second"}]}}
                        """),
                event(12, "step/end", 240, "{\"turn\":2,\"step\":1}"),
                event(13, "turn/end", 250, "{\"turn\":2,\"reason\":{\"kind\":\"completed\"}}"));
        var parsed = new DshArchiveReader.ParsedSession("key", json("{}"), events, "session", Instant.EPOCH);

        var conversation = projector.conversation(parsed, 1, 10);
        var first = conversation.turns().get(0);
        assertThat(first.trigger().kind()).isEqualTo("job");
        assertThat(first.trigger().label()).isEqualTo("后台任务状态更新");
        assertThat(first.userMessage().text()).isEqualTo("follow up");
        assertThat(first.endedAt()).isEqualTo(Instant.ofEpochMilli(160));
        assertThat(first.durationMs()).isEqualTo(60);
        assertThat(first.assistantMessages().get(0).usage()).isNull();
        assertThat(first.assistantMessages().get(0).decodeMs()).isNull();
        assertThat(conversation.turns().get(1).endedAt()).isEqualTo(Instant.ofEpochMilli(250));
        assertThat(conversation.turns().get(1).durationMs()).isEqualTo(50);
        assertThat(conversation.turns().get(1).assistantMessages().get(0).usage().outputTokens()).isEqualTo(5);

        var rows = projector.trajectory(parsed, 1, 10).turns().get(0).records();
        assertThat(rows).extracting(DshTrajectoryResponse.Record::label)
                .containsExactly("后台任务通知", "用户追加消息", "助手消息");
        assertThat(rows.get(2).usage()).isNull();
        assertThat(rows.get(2).decodeMs()).isNull();
    }

    private DshArchiveReader.ParsedSession sample() {
        JsonNode header = json("""
                {"type":"session","version":4,"id":"sess-1","createdAt":1700000000000}
                """);
        List<DshArchiveReader.DshEvent> events = new ArrayList<>();
        events.add(event(1, "turn/start", 1700000000100L, """
                {"turn":1}
                """));
        events.add(event(2, "step/start", 1700000000200L, """
                {"turn":1,"step":1}
                """));
        events.add(event(3, "user/message", 1700000000250L, """
                {"turn":1,"step":1,"content":[{"kind":"text","text":"帮我读文件"}],"source":{"kind":"user"}}
                """));
        events.add(event(4, "assistant/attempt", 1700000000300L, """
                {"turn":1,"step":1,"stream":{"time0":1700000000300,"dt":[120]}}
                """));
        events.add(event(5, "assistant/message", 1700000000600L, """
                {"turn":1,"step":1,
                 "message":{"role":"assistant","source":{"provider":"openai","model":"gpt"},
                   "content":[{"kind":"reasoning","text":"先想想"},
                              {"kind":"text","text":"Bearer secret123"},
                              {"kind":"tool-call","callId":"c1","name":"read_file","arguments":"{\\"path\\":\\"/a\\"}"}]},
                 "usage":{"inputTokens":100,"outputTokens":50,"cacheReadTokens":20,"cacheWriteTokens":10,"reasoningTokens":15}}
                """));
        events.add(event(6, "tool/call", 1700000000650L, """
                {"turn":1,"step":1,"callId":"c1","name":"read_file","target":"/a"}
                """));
        events.add(event(7, "tool/result", 1700000000750L, """
                {"turn":1,"step":1,
                 "message":{"source":{"callId":"c1"},"isError":false,"content":[{"kind":"text","text":"file content"}]}}
                """));
        events.add(event(8, "step/end", 1700000000800L, """
                {"turn":1,"step":1}
                """));
        events.add(event(9, "turn/end", 1700000000850L, """
                {"turn":1,"reason":{"kind":"completed"}}
                """));
        events.add(event(10, "session/title", 1700000000900L, """
                {"title":"读文件会话"}
                """));
        events.add(event(11, "unknown/future-event", 1700000000950L, """
                {"note":"Bearer tok123"}
                """));
        return new DshArchiveReader.ParsedSession("dsh-audit/u1/sess-1/abc.zip", header,
                List.copyOf(events), "sess-1", Instant.ofEpochMilli(1700000000000L));
    }

    private DshArchiveReader.DshEvent event(long seq, String type, long millis, String data) {
        JsonNode dataNode = json(data);
        JsonNode raw = mapper.createObjectNode()
                .put("seq", seq).put("type", type).put("time", millis)
                .set("data", dataNode);
        return new DshArchiveReader.DshEvent(seq, type, Instant.ofEpochMilli(millis), dataNode, raw);
    }

    private JsonNode json(String value) {
        try {
            return mapper.readTree(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
