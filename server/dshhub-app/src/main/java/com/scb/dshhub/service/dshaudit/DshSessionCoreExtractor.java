package com.scb.dshhub.service.dshaudit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import org.springframework.stereotype.Component;

/**
 * 一次流式扫描 DSH 归档 ZIP，只折叠入库所需的核心字段，不把对话正文读入内存。
 *
 * <p>归档格式见设计文档 §1.1：根目录 {@code session.v4.jsonl}，首行 header，
 * 之后每行 {@code {type, seq, time, data}}。解压总量 / 单条目 / 条目数上限仅作 zip bomb 防护。
 */
@Component
public class DshSessionCoreExtractor {
    public static final String SESSION_LOG_ENTRY = "session.v4.jsonl";
    public static final int SUPPORTED_VERSION = 4;
    public static final long MAX_UNCOMPRESSED_BYTES = 4L * 1024 * 1024 * 1024;
    public static final long MAX_ENTRY_BYTES = 1024L * 1024 * 1024;
    public static final int MAX_ENTRIES = 50_000;
    public static final int MAX_HEADER_LINE_BYTES = 64 * 1024;
    public static final int MAX_LINE_BYTES = 1024 * 1024;

    private final ObjectMapper objectMapper;

    public DshSessionCoreExtractor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public record ArchiveCore(String sessionId,
                              String title,
                              Instant firstTurnStartAt,
                              Instant lastTurnEndAt,
                              long totalTokens,
                              boolean coreParseFailed,
                              String parseError) {}

    public ArchiveCore extract(Path archive, String expectedSessionId) {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            validateEntries(zip);
            ZipEntry logEntry = zip.getEntry(SESSION_LOG_ENTRY);
            if (logEntry == null || logEntry.isDirectory()) {
                throw invalidArchive();
            }
            try (var raw = zip.getInputStream(logEntry);
                 var input = new BufferedInputStream(new SizeLimitedInputStream(raw, MAX_ENTRY_BYTES, MAX_UNCOMPRESSED_BYTES))) {
                return parseLog(input, expectedSessionId);
            }
        } catch (DomainBadRequestException e) {
            throw e;
        } catch (IOException e) {
            throw invalidArchive(e);
        }
    }

    private void validateEntries(ZipFile zip) throws IOException {
        long declaredTotal = 0;
        int count = 0;
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            count++;
            if (count > MAX_ENTRIES) {
                throw invalidArchive();
            }
            long size = entry.getSize();
            if (size > MAX_ENTRY_BYTES) {
                throw invalidArchive();
            }
            if (size > 0) {
                declaredTotal = Math.addExact(declaredTotal, size);
                if (declaredTotal > MAX_UNCOMPRESSED_BYTES) {
                    throw invalidArchive();
                }
            }
        }
    }

    private ArchiveCore parseLog(InputStream input, String expectedSessionId) throws IOException {
        byte[] headerBytes = readLine(input, MAX_HEADER_LINE_BYTES);
        if (headerBytes == null) {
            throw invalidArchive();
        }
        JsonNode header = parseJson(headerBytes);
        if (header == null) {
            throw invalidArchive();
        }
        String type = text(header, "type");
        if (!"session".equals(type)) {
            throw invalidArchive();
        }
        int version = intValue(header.get("version"), header.path("data").get("version"));
        String id = firstText(header, "id");
        if (version != SUPPORTED_VERSION || id == null || !id.equals(expectedSessionId)) {
            throw invalidArchive();
        }
        Instant createdAt = instant(firstNode(header, "createdAt"));
        if (createdAt == null) {
            throw invalidArchive();
        }

        String title = null;
        TurnWindow turns = new TurnWindow();
        long totalTokens = 0;
        int validLines = 0;
        int brokenLines = 0;
        byte[] line;
        while ((line = readLine(input, MAX_LINE_BYTES)) != null) {
            if (line.length == 0) {
                continue;
            }
            JsonNode event = parseJson(line);
            if (event == null) {
                brokenLines++;
                continue;
            }
            validLines++;
            String eventType = text(event, "type");
            Instant eventTime = instant(event.get("time"));
            turns.accept(eventType, eventTime);
            JsonNode data = event.path("data");
            if ("session/title".equals(eventType)) {
                String candidate = text(data, "title");
                if (candidate != null && !candidate.isBlank()) {
                    title = candidate;
                }
            } else if ("assistant/message".equals(eventType)) {
                JsonNode usage = data.path("usage");
                if (usage.isObject()) {
                    totalTokens += usageTokens(usage);
                }
            }
        }

        if (validLines == 0 && brokenLines > 0) {
            return new ArchiveCore(id, null, null, null, 0, true,
                    "session.v4.jsonl event lines are not parseable");
        }
        return new ArchiveCore(id, title, turns.firstTurnStartAt(), turns.lastTurnEndAt(),
                totalTokens, false, null);
    }

    /** 基于读时解析结果重算核心字段（reparse 用，不重复解压 ZIP）。 */
    public ArchiveCore extractFromParsed(String expectedSessionId,
                                         JsonNode header,
                                         java.util.List<DshArchiveReader.DshEvent> events) {
        if (header == null || !"session".equals(text(header, "type"))) {
            throw invalidArchive();
        }
        int version = intValue(header.get("version"), header.path("data").get("version"));
        String id = firstText(header, "id");
        Instant createdAt = instant(firstNode(header, "createdAt"));
        if (version != SUPPORTED_VERSION || id == null || !id.equals(expectedSessionId) || createdAt == null) {
            throw invalidArchive();
        }
        String title = null;
        TurnWindow turns = new TurnWindow();
        long totalTokens = 0;
        for (DshArchiveReader.DshEvent event : events) {
            turns.accept(event.type(), event.time());
            JsonNode data = event.data();
            if ("session/title".equals(event.type())) {
                String candidate = text(data, "title");
                if (candidate != null && !candidate.isBlank()) {
                    title = candidate;
                }
            } else if ("assistant/message".equals(event.type())) {
                JsonNode usage = data.path("usage");
                if (usage.isObject()) {
                    totalTokens += usageTokens(usage);
                }
            }
        }
        boolean failed = events.isEmpty();
        return new ArchiveCore(id, title, turns.firstTurnStartAt(), turns.lastTurnEndAt(), totalTokens, failed,
                failed ? "session.v4.jsonl event lines are not parseable" : null);
    }

    /**
     * 实际对话窗口：first_turn_start_at 取最早 turn/start，last_turn_end_at 取最晚 turn/end；
     * 轮次缺少 turn/end 时回退到该轮最后一条事件时间。
     */
    private static final class TurnWindow {
        private Instant firstTurnStartAt;
        private Instant lastTurnEndAt;
        private Instant currentTurnLastEventAt;

        void accept(String type, Instant time) {
            if (time == null) {
                return;
            }
            if ("turn/start".equals(type)) {
                closeOpenTurn();
                if (firstTurnStartAt == null || time.isBefore(firstTurnStartAt)) {
                    firstTurnStartAt = time;
                }
                currentTurnLastEventAt = time;
            } else if ("turn/end".equals(type)) {
                if (lastTurnEndAt == null || time.isAfter(lastTurnEndAt)) {
                    lastTurnEndAt = time;
                }
                currentTurnLastEventAt = null;
            } else if (currentTurnLastEventAt != null && time.isAfter(currentTurnLastEventAt)) {
                currentTurnLastEventAt = time;
            }
        }

        private void closeOpenTurn() {
            if (currentTurnLastEventAt != null
                    && (lastTurnEndAt == null || currentTurnLastEventAt.isAfter(lastTurnEndAt))) {
                lastTurnEndAt = currentTurnLastEventAt;
            }
        }

        Instant firstTurnStartAt() {
            return firstTurnStartAt;
        }

        Instant lastTurnEndAt() {
            closeOpenTurn();
            return lastTurnEndAt;
        }
    }

    /**
     * DSH 0.2.2-rc.5 的 usage.inputTokens 已是未缓存输入；四桶之和为
     * inputTokens(uncachedInput) + outputTokens + cacheReadTokens + cacheWriteTokens，
     * reasoningTokens 是 outputTokens 子集不重复计。
     */
    private long usageTokens(JsonNode usage) {
        long uncached = Math.max(0, longValue(usage, "uncachedInputTokens",
                longValue(usage, "inputTokens", 0)));
        long output = Math.max(0, longValue(usage, "outputTokens", 0));
        long cacheRead = Math.max(0, longValue(usage, "cacheReadTokens", 0));
        long cacheWrite = Math.max(0, longValue(usage, "cacheWriteTokens", 0));
        return uncached + output + cacheRead + cacheWrite;
    }

    private JsonNode parseJson(byte[] bytes) {
        try {
            JsonNode node = objectMapper.readTree(bytes);
            return node != null && node.isObject() ? node : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** 读取一行（不含换行符），超过 limit 时抛非法归档，防止超长行拖垮解析器。 */
    private byte[] readLine(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int current;
        while ((current = input.read()) != -1) {
            if (current == '\n') {
                if (buffer.size() == 0) {
                    return new byte[0];
                }
                return stripCr(buffer.toByteArray());
            }
            if (buffer.size() >= limit) {
                throw invalidArchive();
            }
            buffer.write(current);
        }
        return buffer.size() == 0 ? null : stripCr(buffer.toByteArray());
    }

    private byte[] stripCr(byte[] bytes) {
        int length = bytes.length;
        return length > 0 && bytes[length - 1] == '\r' ? java.util.Arrays.copyOf(bytes, length - 1) : bytes;
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private String firstText(JsonNode node, String field) {
        JsonNode value = firstNode(node, field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private JsonNode firstNode(JsonNode node, String field, String... nested) {
        JsonNode value = node.get(field);
        if (value != null && !value.isNull()) {
            return value;
        }
        JsonNode data = node.path("data");
        value = data.get(field);
        if (value != null && !value.isNull()) {
            return value;
        }
        for (String parent : nested) {
            JsonNode child = node.path(parent);
            value = child.get(field);
            if (value != null && !value.isNull()) {
                return value;
            }
        }
        return null;
    }

    private int intValue(JsonNode... candidates) {
        if (candidates == null) {
            return -1;
        }
        for (JsonNode node : candidates) {
            if (node != null && node.isValueNode()) {
                try {
                    return node.asInt();
                } catch (NumberFormatException ignored) {
                    return -1;
                }
            }
        }
        return -1;
    }

    private long longValue(JsonNode node, String field, long fallback) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isNumber()) {
            return fallback;
        }
        return value.asLong();
    }

    private Instant instant(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            if (node.isNumber()) {
                return Instant.ofEpochMilli(node.asLong());
            }
            String value = node.asText();
            return value == null || value.isBlank() ? null : Instant.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private DomainBadRequestException invalidArchive() {
        return new DomainBadRequestException("error.dshArchive.invalidArchive");
    }

    private DomainBadRequestException invalidArchive(Throwable cause) {
        return (DomainBadRequestException) invalidArchive().initCause(cause);
    }

    /** 实际解压字节数二次校验，避免 ZIP 中央目录声明大小与实际内容不一致。 */
    private static final class SizeLimitedInputStream extends java.io.FilterInputStream {
        private final long perEntryLimit;
        private final long totalLimit;
        private long entryRead;
        private long totalRead;

        private SizeLimitedInputStream(InputStream in, long perEntryLimit, long totalLimit) {
            super(in);
            this.perEntryLimit = perEntryLimit;
            this.totalLimit = totalLimit;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value != -1) {
                count(1);
            }
            return value;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int read = super.read(b, off, len);
            if (read > 0) {
                count(read);
            }
            return read;
        }

        private void count(int bytes) throws IOException {
            entryRead += bytes;
            totalRead += bytes;
            if (entryRead > perEntryLimit || totalRead > totalLimit) {
                throw new ZipException("Archive decompression limit exceeded");
            }
        }
    }
}
