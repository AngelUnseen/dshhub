package com.scb.dshhub.service.dshaudit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DshSessionCoreExtractorTest {

    private final DshSessionCoreExtractor extractor = new DshSessionCoreExtractor(new ObjectMapper());

    @Test
    void shouldExtractCoreFieldsFromValidArchive(@TempDir Path dir) throws IOException {
        String log = String.join("\n",
                "{\"type\":\"session\",\"version\":4,\"id\":\"sess-1\",\"createdAt\":1766881920000,\"cwd\":\"/tmp/demo\"}",
                "{\"type\":\"turn/start\",\"seq\":1,\"time\":1766881921000,\"data\":{}}",
                "{\"type\":\"assistant/message\",\"seq\":2,\"time\":1766881922000,\"data\":{\"usage\":{\"inputTokens\":900,\"outputTokens\":100,\"cacheReadTokens\":14000,\"cacheWriteTokens\":50,\"reasoningTokens\":20}}}",
                "{\"type\":\"session/title\",\"seq\":3,\"time\":1766881923000,\"data\":{\"title\":\"修复登录问题\"}}",
                "{\"type\":\"session/title\",\"seq\":4,\"time\":1766881924000,\"data\":{\"title\":\"修复登录 401\"}}",
                "{\"type\":\"assistant/message\",\"seq\":5,\"time\":1766881925000,\"data\":{\"usage\":{\"inputTokens\":10,\"outputTokens\":20,\"cacheReadTokens\":30,\"cacheWriteTokens\":0}}}",
                "{\"type\":\"turn/end\",\"seq\":6,\"time\":1766881926000,\"data\":{}}");
        Path zip = writeZip(dir, Map.of("session.v4.jsonl", log, "media/a.png", "binary"));

        var core = extractor.extract(zip, "sess-1");

        assertThat(core.sessionId()).isEqualTo("sess-1");
        assertThat(core.firstTurnStartAt()).isEqualTo(Instant.ofEpochMilli(1766881921000L));
        assertThat(core.lastTurnEndAt()).isEqualTo(Instant.ofEpochMilli(1766881926000L));
        assertThat(core.title()).isEqualTo("修复登录 401");
        assertThat(core.totalTokens()).isEqualTo(900 + 100 + 14000 + 50 + 10 + 20 + 30);
        assertThat(core.coreParseFailed()).isFalse();
        assertThat(core.parseError()).isNull();
    }

    @Test
    void shouldSkipBrokenSingleLineAndKeepCoreFields(@TempDir Path dir) throws IOException {
        String log = String.join("\n",
                "{\"type\":\"session\",\"version\":4,\"id\":\"sess-1\",\"createdAt\":1766881920000}",
                "{\"type\":\"turn/start\",\"seq\":1,\"time\":1766881921000,\"data\":{}}",
                "{broken json",
                "{\"type\":\"session/title\",\"seq\":2,\"time\":1766881922000,\"data\":{\"title\":\"有效标题\"}}");
        Path zip = writeZip(dir, Map.of("session.v4.jsonl", log));

        var core = extractor.extract(zip, "sess-1");

        assertThat(core.coreParseFailed()).isFalse();
        assertThat(core.title()).isEqualTo("有效标题");
        assertThat(core.firstTurnStartAt()).isEqualTo(Instant.ofEpochMilli(1766881921000L));
        // 缺少 turn/end：回退到该轮最后一条事件时间
        assertThat(core.lastTurnEndAt()).isEqualTo(Instant.ofEpochMilli(1766881922000L));
    }

    @Test
    void shouldMarkFailedWhenAllEventLinesAreUnparseable(@TempDir Path dir) throws IOException {
        String log = String.join("\n",
                "{\"type\":\"session\",\"version\":4,\"id\":\"sess-1\",\"createdAt\":1766881920000}",
                "{broken one",
                "{broken two");
        Path zip = writeZip(dir, Map.of("session.v4.jsonl", log));

        var core = extractor.extract(zip, "sess-1");

        assertThat(core.coreParseFailed()).isTrue();
        assertThat(core.parseError()).isNotBlank();
        assertThat(core.title()).isNull();
        assertThat(core.firstTurnStartAt()).isNull();
        assertThat(core.lastTurnEndAt()).isNull();
        assertThat(core.totalTokens()).isZero();
    }

    @Test
    void shouldRejectMissingSessionLog(@TempDir Path dir) throws IOException {
        Path zip = writeZip(dir, Map.of("readme.txt", "no log"));

        assertThatThrownBy(() -> extractor.extract(zip, "sess-1"))
                .isInstanceOf(DomainBadRequestException.class)
                .extracting("messageCode").isEqualTo("error.dshArchive.invalidArchive");
    }

    @Test
    void shouldRejectUnsupportedVersionOrMismatchedSessionId(@TempDir Path dir) throws IOException {
        String badVersion = "{\"type\":\"session\",\"version\":3,\"id\":\"sess-1\",\"createdAt\":1766881920000}";
        String badId = "{\"type\":\"session\",\"version\":4,\"id\":\"other\",\"createdAt\":1766881920000}";
        String badType = "{\"type\":\"other\",\"version\":4,\"id\":\"sess-1\",\"createdAt\":1766881920000}";

        for (String header : new String[]{badVersion, badId, badType}) {
            Path zip = writeZip(dir, Map.of("session.v4.jsonl", header));
            assertThatThrownBy(() -> extractor.extract(zip, "sess-1"))
                    .isInstanceOf(DomainBadRequestException.class)
                    .extracting("messageCode").isEqualTo("error.dshArchive.invalidArchive");
        }
    }

    @Test
    void shouldRejectCorruptedZip(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("broken.zip");
        Files.writeString(zip, "not a zip", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> extractor.extract(zip, "sess-1"))
                .isInstanceOf(DomainBadRequestException.class)
                .extracting("messageCode").isEqualTo("error.dshArchive.invalidArchive");
    }

    private Path writeZip(Path dir, Map<String, String> entries) throws IOException {
        Path zip = Files.createTempFile(dir, "dsh-", ".zip");
        Map<String, String> ordered = new LinkedHashMap<>(entries);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (var entry : ordered.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return zip;
    }
}
