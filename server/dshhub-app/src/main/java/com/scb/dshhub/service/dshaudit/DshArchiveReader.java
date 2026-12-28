package com.scb.dshhub.service.dshaudit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheStats;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;
import com.scb.dshhub.storage.ObjectStorageService;
import com.scb.dshhub.storage.StorageAccessException;
import jakarta.annotation.PreDestroy;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.springframework.stereotype.Component;

/**
 * 按 {@code session_object_key} 从对象存储读取归档 ZIP 并做读时解析。
 *
 * <p>解析后的不可变事件列表用 Guava Cache 做 LRU（最多 20 条 / 30 分钟），
 * 单次解析 5 秒超时、节点级并发上限 4；归档替换或对象删除时按 key 失效。
 */
@Component
public class DshArchiveReader {

    public static final int MAX_CACHE_SIZE = 20;
    public static final Duration CACHE_TTL = Duration.ofMinutes(30);
    public static final Duration PARSE_TIMEOUT = Duration.ofSeconds(5);
    public static final int MAX_PARSE_CONCURRENCY = 4;

    private final ObjectStorageService storage;
    private final ObjectMapper objectMapper;
    private final Cache<String, ParsedSession> cache;
    private final Semaphore parsePermits = new Semaphore(MAX_PARSE_CONCURRENCY);
    private final ExecutorService parseExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public DshArchiveReader(ObjectStorageService storage, ObjectMapper objectMapper) {
        this(storage, objectMapper, CacheBuilder.newBuilder()
                .maximumSize(MAX_CACHE_SIZE)
                .expireAfterWrite(CACHE_TTL)
                .recordStats()
                .build());
    }

    /** 供测试注入短 TTL 缓存。 */
    public DshArchiveReader(ObjectStorageService storage, ObjectMapper objectMapper,
                            Cache<String, ParsedSession> cache) {
        this.storage = storage;
        this.objectMapper = objectMapper;
        this.cache = cache;
        this.parseExecutor = Executors.newFixedThreadPool(MAX_PARSE_CONCURRENCY, runnable -> {
            Thread thread = new Thread(runnable, "dsh-audit-archive-reader");
            thread.setDaemon(true);
            return thread;
        });
    }

    @PreDestroy
    public void shutdown() {
        parseExecutor.shutdownNow();
    }

    public record DshEvent(long seq, String type, Instant time, JsonNode data, JsonNode raw) {}

    public record ParsedSession(String objectKey, JsonNode header, List<DshEvent> events,
                                String sessionId, Instant createdAt) {}

    public ParsedSession read(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            throw notFound();
        }
        ParsedSession cached = cache.getIfPresent(objectKey);
        if (cached != null) {
            return cached;
        }
        if (!storage.exists(objectKey)) {
            throw notFound();
        }
        if (!parsePermits.tryAcquire()) {
            throw unavailable();
        }
        try {
            Future<ParsedSession> future = parseExecutor.submit(() -> parseArchive(objectKey));
            try {
                ParsedSession parsed = future.get(PARSE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
                cache.put(objectKey, parsed);
                return parsed;
            } catch (TimeoutException e) {
                future.cancel(true);
                throw unavailable();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                future.cancel(true);
                throw unavailable();
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof DomainNotFoundException notFoundException) {
                    throw notFoundException;
                }
                if (cause instanceof DomainBadRequestException badRequest) {
                    throw badRequest;
                }
                if (cause instanceof com.scb.dshhub.domain.shared.exception.DomainUnprocessableEntityException unprocessable) {
                    throw unprocessable;
                }
                throw unavailable();
            }
        } finally {
            parsePermits.release();
        }
    }

    /** 打开归档原始字节流（代理下载，不走缓存）。 */
    public InputStream openArchive(String objectKey) {
        if (objectKey == null || objectKey.isBlank() || !storage.exists(objectKey)) {
            throw notFound();
        }
        try {
            return storage.getObject(objectKey);
        } catch (StorageAccessException e) {
            throw unavailable();
        }
    }

    /** 只读 ZIP 中央目录列出附件，不解压正文。 */
    public com.scb.dshhub.dto.dshaudit.DshAttachmentListResponse listAttachments(
            String objectKey, int page, int size) {
        if (objectKey == null || objectKey.isBlank() || !storage.exists(objectKey)) {
            throw notFound();
        }
        List<com.scb.dshhub.dto.dshaudit.DshAttachmentListResponse.Item> all = new ArrayList<>();
        boolean missing = false;
        try (InputStream remote = storage.getObject(objectKey);
             var zip = new java.util.zip.ZipInputStream(remote)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if ("attachments-missing.txt".equals(name)) {
                    missing = true;
                    continue;
                }
                if (!name.startsWith("media/") && !name.startsWith("files/")) {
                    continue;
                }
                String fileName = name.substring(name.lastIndexOf('/') + 1);
                all.add(new com.scb.dshhub.dto.dshaudit.DshAttachmentListResponse.Item(
                        name,
                        name.startsWith("media/") ? "MEDIA" : "FILE",
                        fileName,
                        mediaType(fileName),
                        Math.max(0, entry.getSize()),
                        null));
            }
        } catch (StorageAccessException e) {
            throw unavailable();
        } catch (IOException e) {
            throw parseFailed();
        }
        List<com.scb.dshhub.dto.dshaudit.DshAttachmentListResponse.Item> pageItems = all.stream()
                .skip((long) page * size).limit(size).toList();
        return new com.scb.dshhub.dto.dshaudit.DshAttachmentListResponse(
                pageItems, missing, all.size(), page, size);
    }

    /** 按 entryPath 从 ZIP 抽出单个附件到临时文件；调用方负责关闭并删除临时文件。 */
    public AttachmentStream extractAttachment(String objectKey, String entryPath) {
        if (objectKey == null || objectKey.isBlank() || !storage.exists(objectKey)) {
            throw notFound();
        }
        if (entryPath == null || !isAllowedAttachmentPath(entryPath)) {
            throw new com.scb.dshhub.domain.shared.exception.DomainBadRequestException(
                    "error.dshSession.attachmentNotFound");
        }
        Path staged = null;
        try (InputStream remote = storage.getObject(objectKey);
             var zip = new java.util.zip.ZipInputStream(remote)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entryPath.equals(entry.getName()) && !entry.isDirectory()) {
                    staged = Files.createTempFile("dsh-audit-attachment-", ".bin");
                    try (var out = Files.newOutputStream(staged)) {
                        zip.transferTo(out);
                    }
                    return new AttachmentStream(staged, mediaType(entryPath));
                }
            }
            throw new com.scb.dshhub.domain.shared.exception.DomainNotFoundException(
                    "error.dshSession.attachmentNotFound");
        } catch (DomainNotFoundException | com.scb.dshhub.domain.shared.exception.DomainBadRequestException e) {
            throw e;
        } catch (StorageAccessException e) {
            deleteQuietly(staged);
            throw unavailable();
        } catch (IOException e) {
            deleteQuietly(staged);
            throw parseFailed();
        }
    }

    private void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // best effort cleanup
            }
        }
    }

    public record AttachmentStream(Path file, String mediaType) implements AutoCloseable {
        public InputStream open() throws IOException {
            return Files.newInputStream(file);
        }

        @Override
        public void close() {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) {
                // best effort cleanup
            }
        }
    }

    private boolean isAllowedAttachmentPath(String entryPath) {
        return (entryPath.startsWith("media/") || entryPath.startsWith("files/"))
                && !entryPath.contains("..") && !entryPath.contains("\\")
                && !entryPath.contains("\0");
    }

    private String mediaType(String fileName) {
        String lower = fileName.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".txt") || lower.endsWith(".md")) return "text/plain";
        if (lower.endsWith(".json")) return "application/json";
        return "application/octet-stream";
    }

    public void invalidate(String objectKey) {
        if (objectKey != null) {
            cache.invalidate(objectKey);
        }
    }

    public CacheStats cacheStats() {
        return cache.stats();
    }

    private ParsedSession parseArchive(String objectKey) {
        Path staged = null;
        try (InputStream remote = storage.getObject(objectKey)) {
            staged = Files.createTempFile("dsh-audit-read-", ".zip");
            try (var out = Files.newOutputStream(staged)) {
                remote.transferTo(out);
            }
            try (ZipFile zip = new ZipFile(staged.toFile())) {
                validateEntries(zip);
                ZipEntry logEntry = zip.getEntry(DshSessionCoreExtractor.SESSION_LOG_ENTRY);
                if (logEntry == null || logEntry.isDirectory()) {
                    throw parseFailed();
                }
                try (var raw = zip.getInputStream(logEntry);
                     var input = new BufferedInputStream(raw)) {
                    return parseLog(objectKey, input);
                }
            }
        } catch (DomainBadRequestException | DomainNotFoundException e) {
            throw e;
        } catch (StorageAccessException e) {
            throw unavailable();
        } catch (IOException | RuntimeException e) {
            throw parseFailed();
        } finally {
            if (staged != null) {
                try {
                    Files.deleteIfExists(staged);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            }
        }
    }

    private void validateEntries(ZipFile zip) throws IOException {
        long declaredTotal = 0;
        int count = 0;
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (++count > DshSessionCoreExtractor.MAX_ENTRIES) {
                throw parseFailed();
            }
            long size = entry.getSize();
            if (size > DshSessionCoreExtractor.MAX_ENTRY_BYTES) {
                throw parseFailed();
            }
            if (size > 0) {
                declaredTotal = Math.addExact(declaredTotal, size);
                if (declaredTotal > DshSessionCoreExtractor.MAX_UNCOMPRESSED_BYTES) {
                    throw parseFailed();
                }
            }
        }
    }

    private ParsedSession parseLog(String objectKey, InputStream input) throws IOException {
        byte[] headerBytes = readLine(input, DshSessionCoreExtractor.MAX_HEADER_LINE_BYTES);
        if (headerBytes == null) {
            throw parseFailed();
        }
        JsonNode header = parseJson(headerBytes);
        if (header == null || !"session".equals(text(header, "type"))) {
            throw parseFailed();
        }
        int version = intValue(header.get("version"), header.path("data").get("version"));
        if (version != DshSessionCoreExtractor.SUPPORTED_VERSION) {
            throw parseFailed();
        }
        String sessionId = firstText(header, "id");
        Instant createdAt = instant(firstNode(header, "createdAt"));
        if (sessionId == null || createdAt == null) {
            throw parseFailed();
        }

        List<DshEvent> events = new ArrayList<>();
        byte[] line;
        while ((line = readLine(input, DshSessionCoreExtractor.MAX_LINE_BYTES)) != null) {
            if (line.length == 0) {
                continue;
            }
            JsonNode event = parseJson(line);
            if (event == null) {
                continue; // 单行 JSON 损坏跳过，未知类型透传
            }
            long seq = longValue(event, "seq", events.size() + 1L);
            String type = text(event, "type");
            Instant time = instant(event.get("time"));
            JsonNode data = event.path("data");
            events.add(new DshEvent(seq, type, time, data.deepCopy(), event.deepCopy()));
        }
        return new ParsedSession(objectKey, header.deepCopy(), List.copyOf(events), sessionId, createdAt);
    }

    private JsonNode parseJson(byte[] bytes) {
        try {
            JsonNode node = objectMapper.readTree(bytes);
            return node != null && node.isObject() ? node : null;
        } catch (IOException e) {
            return null;
        }
    }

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
                throw parseFailed();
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

    private JsonNode firstNode(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value != null && !value.isNull()) {
            return value;
        }
        JsonNode data = node.path("data");
        value = data.get(field);
        return value != null && !value.isNull() ? value : null;
    }

    private int intValue(JsonNode... candidates) {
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
        return value != null && value.isNumber() ? value.asLong() : fallback;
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

    private DomainNotFoundException notFound() {
        return new DomainNotFoundException("error.dshSession.notFound");
    }

    private DomainUnavailableException unavailable() {
        return new DomainUnavailableException("error.dshSession.archiveUnavailable");
    }

    private com.scb.dshhub.domain.shared.exception.DomainUnprocessableEntityException parseFailed() {
        return new com.scb.dshhub.domain.shared.exception.DomainUnprocessableEntityException(
                "error.dshSession.parseFailed");
    }
}
