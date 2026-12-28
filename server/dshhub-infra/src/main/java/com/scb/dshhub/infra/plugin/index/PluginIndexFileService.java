package com.scb.dshhub.infra.plugin.index;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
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
 * 插件索引源文件的读写服务。
 */
@Component
public class PluginIndexFileService {

    private static final Logger log = LoggerFactory.getLogger(PluginIndexFileService.class);

    private static final String CONTENT_TYPE = "application/json; charset=utf-8";

    private final ObjectStorageService objectStorageService;
    private final Clock clock;
    private final ObjectMapper objectMapper;
    private final PluginIndexFilePointerWriter pointerWriter;

    /**
     * 创建索引发布适配器。
     *
     * @param objectStorageService 对象存储服务
     * @param clock 指针 {@code builtAt} 使用的时钟
     */
    public PluginIndexFileService(ObjectStorageService objectStorageService, Clock clock) {
        this.objectStorageService = objectStorageService;
        this.clock = clock;
        this.objectMapper = new ObjectMapper();
        this.pointerWriter = new PluginIndexFilePointerWriter();
    }

    /**
     * 发布一份插件索引：先写不可变的版本化正文，再单键覆盖当前指针。
     *
     * <p>两步都在本方法内完成，调用方只需关心"整份索引是否发布成功"。
     * 指针只有在正文确认落地后才会切换；版本键已存在且字节不同则抛冲突，不切换指针。
     *
     * @param body 索引 JSON 字节，不能为空
     * @param gen 索引世代，决定版本化键 {@code plugin-index/v{gen:010d}.json}
     * @return 已发布引用（key / sha256 / size / gen），供调用方落库记录
     * @throws IllegalArgumentException {@code body} 为空时
     * @throws IndexGenerationConflictException 同世代版本键已存在且字节不同时
     */
    public PluginIndexFileRef writePluginIndexFile(byte[] body, long gen) {
        if (body == null || body.length == 0) {
            throw new IllegalArgumentException("index body must not be empty");
        }
        PluginIndexFileRef ref = writeVersioned(body, gen);
        switchPointer(ref);
        return ref;
    }

    /**
     * 读取当前索引指针对象 {@code plugin-index/current.json}。
     *
     * <p>指针不存在、损坏或缺少 {@code key} / {@code gen} 时返回 {@link Optional#empty()}，
     * 不抛异常（读路径据此按 404 处理）。
     *
     * @return 解析后的指针；不存在或不可解析时为空
     */
    public Optional<PluginIndexFilePointer> readPluginIndexFilePointer() {
        String key = PluginMarketContract.INDEX_POINTER_KEY;
        if (!objectStorageService.exists(key)) {
            return Optional.empty();
        }
        try (InputStream stream = objectStorageService.getObject(key)) {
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
            return Optional.of(new PluginIndexFilePointer(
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

    /**
     * 读取指针所指向的版本化索引正文。
     *
     * @param pointer 由 {@link #readPluginIndexFilePointer()} 解析出的当前指针
     * @return 索引 JSON 字节
     * @throws IllegalArgumentException 指针为空或其中的 {@code key} 为空时
     * @throws UncheckedIOException 对象存储读取失败时
     */
    public byte[] readPluginIndexFile(PluginIndexFilePointer pointer) {
        if (pointer == null || pointer.key() == null || pointer.key().isBlank()) {
            throw new IllegalArgumentException("index key must not be blank");
        }
        return readVersioned(pointer.key());
    }

    private PluginIndexFileRef writeVersioned(byte[] body, long gen) {
        String key = PluginMarketContract.indexObjectKey(gen);
        // 版本键不可变：已存在即不再覆盖（重复构建同一代要么是重试，要么是缺陷，两者都不该改字节）。
        // 但返回的 ref 会被写进指针的 sha256 / size，所以必须确认"存储里的字节就是这份 body"：
        // 只认 exists() 就返回新字节的 ref，会让指针描述一份不存在的正文（DB 重置后 gen 重来、
        // 版本键被上一轮旧产物占住时就会发生），客户端按 sha 校验/解析会整份拒绝。
        if (objectStorageService.exists(key)) {
            byte[] existing = readVersioned(key);
            if (!Arrays.equals(existing, body)) {
                throw new IndexGenerationConflictException(key, sha256Hex(existing), sha256Hex(body));
            }
            log.debug("Versioned plugin index already holds the same bytes, keeping it: {}", key);
            return new PluginIndexFileRef(key, sha256Hex(existing), existing.length, gen);
        }
        try (InputStream stream = new ByteArrayInputStream(body)) {
            objectStorageService.putObject(key, stream, body.length, CONTENT_TYPE);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to publish the versioned plugin index", e);
        }
        return new PluginIndexFileRef(key, sha256Hex(body), body.length, gen);
    }

    private void switchPointer(PluginIndexFileRef ref) {
        String previous = readPluginIndexFilePointer()
                .map(PluginIndexFilePointer::key)
                .filter(key -> !key.equals(ref.key()))
                .orElse(null);
        PluginIndexFilePointer pointer = new PluginIndexFilePointer(
                PluginMarketContract.PLUGIN_INDEX_FORMAT,
                ref.gen(),
                ref.key(),
                ref.sha256(),
                ref.size(),
                Instant.now(clock),
                previous);
        byte[] body = pointerWriter.write(pointer);
        try (InputStream stream = new ByteArrayInputStream(body)) {
            objectStorageService.putObject(PluginMarketContract.INDEX_POINTER_KEY, stream, body.length, CONTENT_TYPE);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to switch the plugin index pointer", e);
        }
    }

    private byte[] readVersioned(String key) {
        try (InputStream stream = objectStorageService.getObject(key)) {
            return stream.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read the versioned plugin index", e);
        }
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
