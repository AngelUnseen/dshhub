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
        assertThat(projector.eventDetail(parsed, 11).payload().toString())
                .contains(DshAuditRedactor.MASK).doesNotContain("tok123");
        assertThat(projector.recordDetail(parsed, "e-9999")).isNull();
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
