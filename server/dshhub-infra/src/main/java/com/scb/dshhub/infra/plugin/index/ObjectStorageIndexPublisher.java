package com.scb.dshhub.infra.plugin.index;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.index.IndexPointer;
import com.scb.dshhub.domain.plugin.index.IndexPointerWriter;
import com.scb.dshhub.domain.plugin.index.PluginIndexPublisherPort;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.index.PublishedIndexRef;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 索引发布适配器：版本化正文键 + 指针覆盖 PUT（design §8.3）。
 *
 * <p>"S3 无 rename"的替代机制就是本类的两条不变量：
 * <ol>
 *   <li><b>版本键不可变</b>：{@code dsh/index/v{gen:010d}.json} 一旦存在就不再写，
 *       同 {@code gen} 重跑也不会改字节（内容寻址语义由 {@code gen} 保证）；</li>
 *   <li><b>指针单键覆盖</b>：{@code PUT dsh/index/current.json} 在 S3 与本地文件实现上都是
 *       原子可见，读方要么旧要么新，不存在"读到半个对象"的窗口。</li>
 * </ol>
 *
 * <p>读指针解析失败时返回 {@link Optional#empty()} 而不是抛异常：读路径不能因为一份损坏的
 * 指针把 {@code /dsh/index.json} 变成 5xx——上层会按"指针未生成"返回 404，DSH 继续用缓存。
 */
@Component
public class ObjectStorageIndexPublisher implements PluginIndexPublisherPort {

    private static final Logger log = LoggerFactory.getLogger(ObjectStorageIndexPublisher.class);

    private static final String CONTENT_TYPE = "application/json; charset=utf-8";

    private final ObjectStorageService objectStorage;
    private final Clock clock;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final IndexPointerWriter pointerWriter = new IndexPointerWriter();

    public ObjectStorageIndexPublisher(ObjectStorageService objectStorage, Clock clock) {
        this.objectStorage = objectStorage;
        this.clock = clock;
    }

    @Override
    public PublishedIndexRef publishVersioned(byte[] body, long gen) {
        if (body == null || body.length == 0) {
            throw new IllegalArgumentException("index body must not be empty");
        }
        String key = PluginMarketContract.indexObjectKey(gen);
        // 版本键不可变：已存在即不再覆盖（重复构建同一代要么是重试，要么是缺陷，两者都不该改字节）。
        // 但返回的 ref 会被写进指针的 sha256 / size，所以必须确认"存储里的字节就是这份 body"：
        // 只认 exists() 就返回新字节的 ref，会让指针描述一份不存在的正文（DB 重置后 gen 重来、
        // 版本键被上一轮旧产物占住时就会发生），客户端按 sha 校验/解析会整份拒绝。
        if (objectStorage.exists(key)) {
            byte[] existing = readVersioned(key);
            if (!Arrays.equals(existing, body)) {
                throw new IndexGenerationConflictException(key, sha256Hex(existing), sha256Hex(body));
            }
            log.debug("Versioned plugin index already holds the same bytes, keeping it: {}", key);
            return new PublishedIndexRef(key, sha256Hex(existing), existing.length, gen);
        }
        try (InputStream stream = new ByteArrayInputStream(body)) {
            objectStorage.putObject(key, stream, body.length, CONTENT_TYPE);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to publish the versioned plugin index", e);
        }
        return new PublishedIndexRef(key, sha256Hex(body), body.length, gen);
    }

    @Override
    public void switchPointer(PublishedIndexRef ref) {
        if (ref == null || ref.key() == null) {
            throw new IllegalArgumentException("published ref must not be null");
        }
        String previous = readPointer()
                .map(IndexPointer::key)
                .filter(key -> !key.equals(ref.key()))
                .orElse(null);
        IndexPointer pointer = new IndexPointer(
                PluginMarketContract.PLUGIN_INDEX_FORMAT,
                ref.gen(),
                ref.key(),
                ref.sha256(),
                ref.size(),
                Instant.now(clock),
                previous);
        byte[] body = pointerWriter.write(pointer);
        try (InputStream stream = new ByteArrayInputStream(body)) {
            objectStorage.putObject(PluginMarketContract.INDEX_POINTER_KEY, stream, body.length, CONTENT_TYPE);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to switch the plugin index pointer", e);
        }
    }

    @Override
    public Optional<IndexPointer> readPointer() {
        String key = PluginMarketContract.INDEX_POINTER_KEY;
        if (!objectStorage.exists(key)) {
            return Optional.empty();
        }
        try (InputStream stream = objectStorage.getObject(key)) {
            byte[] bytes = stream.readAllBytes();
            JsonNode node = objectMapper.readTree(bytes);
            if (node == null || !node.hasNonNull("key") || !node.hasNonNull("gen")) {
                log.warn("Plugin index pointer is incomplete; treating it as absent");
                return Optional.empty();
            }
            String previous = node.hasNonNull("previous") ? node.get("previous").asText() : null;
            Instant builtAt = node.hasNonNull("builtAt") && !node.get("builtAt").asText().isBlank()
                    ? Instant.parse(node.get("builtAt").asText())
                    : null;
            return Optional.of(new IndexPointer(
                    node.path("format").asInt(PluginMarketContract.PLUGIN_INDEX_FORMAT),
                    node.get("gen").asLong(),
                    node.get("key").asText(),
                    node.path("sha256").asText(""),
                    node.path("size").asLong(0),
                    builtAt,
                    previous));
        } catch (IOException | RuntimeException e) {
            log.warn("Failed to read the plugin index pointer ({}); treating it as absent",
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    @Override
    public byte[] readVersioned(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("index key must not be blank");
        }
        try (InputStream stream = objectStorage.getObject(key)) {
            return stream.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read the versioned plugin index", e);
        }
    }

    @Override
    public Optional<String> currentKey() {
        return readPointer().map(IndexPointer::key);
    }

    /** 指针对象的 sha256 用它自己的一致性校验（{@code /dsh/index.json} 的 {@code sha256} 字段）。 */
    static String sha256Hex(byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the plugin index contract", e);
        }
    }
}
