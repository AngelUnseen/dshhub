package com.scb.dshhub.infra.plugin.index;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.index.IndexPointer;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.index.PublishedIndexRef;
import com.scb.dshhub.storage.ObjectMetadata;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 索引发布适配器的两条不变量（design §8.3）。
 *
 * <p>S3 没有 rename，因此"原子切换"只能靠<b>单键覆盖 PUT</b>；而"同一代不会被改写"
 * 只能靠<b>版本键不可变</b>。这两条一旦破掉，读方就会看到"指针指向的正文与 sha256 不符"
 * 或者"两个副本各写一半"——都属于无法回滚的事故，所以逐条钉住。
 */
class ObjectStorageIndexPublisherTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private final ObjectMapper objectMapper = new ObjectMapper();

    private InMemoryObjectStorage storage;
    private ObjectStorageIndexPublisher publisher;

    @BeforeEach
    void setUp() {
        storage = new InMemoryObjectStorage();
        publisher = new ObjectStorageIndexPublisher(storage, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("版本化正文写到 dsh/index/v{gen:010d}.json，并返回 sha256 与字节数")
    void publishVersionedWritesTheVersionedKey() {
        byte[] body = "{\"format\":1}".getBytes(StandardCharsets.UTF_8);

        PublishedIndexRef ref = publisher.publishVersioned(body, 7L);

        assertThat(ref.key()).isEqualTo("dsh/index/v0000000007.json");
        assertThat(ref.gen()).isEqualTo(7L);
        assertThat(ref.size()).isEqualTo(body.length);
        assertThat(ref.sha256()).isEqualTo(ObjectStorageIndexPublisher.sha256Hex(body));
        assertThat(storage.read("dsh/index/v0000000007.json")).isEqualTo(body);
    }

    @Test
    @DisplayName("同一代重复发布相同字节：不改写、只写一次")
    void publishVersionedNeverOverwritesAnExistingGeneration() {
        byte[] body = "{\"format\":1,\"plugins\":[]}".getBytes(StandardCharsets.UTF_8);

        PublishedIndexRef first = publisher.publishVersioned(body, 3L);
        PublishedIndexRef second = publisher.publishVersioned(body, 3L);

        assertThat(storage.read("dsh/index/v0000000003.json")).isEqualTo(body);
        assertThat(storage.putCount("dsh/index/v0000000003.json")).isEqualTo(1);
        assertThat(second.sha256()).isEqualTo(first.sha256());
        assertThat(second.size()).isEqualTo(first.size());
    }

    @Test
    @DisplayName("同一代已存在不同字节：抛冲突而不是返回新 ref（否则指针会描述不存在的正文）")
    void publishVersionedRejectsDifferentBytesForTheSameGeneration() {
        byte[] stored = "{\"format\":1,\"metadata\":{\"categories\":[]}}".getBytes(StandardCharsets.UTF_8);
        byte[] incoming = "{\"format\":1,\"metadata\":{\"categories\":{}}}".getBytes(StandardCharsets.UTF_8);
        storage.put("dsh/index/v0000000003.json", stored);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> publisher.publishVersioned(incoming, 3L))
                .isInstanceOf(IndexGenerationConflictException.class)
                .hasMessageContaining("dsh/index/v0000000003.json")
                .hasMessageContaining(ObjectStorageIndexPublisher.sha256Hex(stored));

        assertThat(storage.read("dsh/index/v0000000003.json")).isEqualTo(stored);
        assertThat(storage.putCount("dsh/index/v0000000003.json")).isEqualTo(1);
        assertThat(publisher.readPointer()).isEmpty();
    }

    @Test
    @DisplayName("切指针写入 7 个字段；首代没有 previous")
    void switchPointerWritesEveryFieldWithoutPreviousOnTheFirstGeneration() throws IOException {
        PublishedIndexRef ref = publisher.publishVersioned(bytes("{\"format\":1}"), 1L);

        publisher.switchPointer(ref);

        byte[] pointerBytes = storage.read(PluginMarketContract.INDEX_POINTER_KEY);
        JsonNode node = objectMapper.readTree(pointerBytes);
        assertThat(node.path("format").asInt()).isEqualTo(PluginMarketContract.PLUGIN_INDEX_FORMAT);
        assertThat(node.path("gen").asLong()).isEqualTo(1L);
        assertThat(node.path("key").asText()).isEqualTo(ref.key());
        assertThat(node.path("sha256").asText()).isEqualTo(ref.sha256());
        assertThat(node.path("size").asLong()).isEqualTo(ref.size());
        assertThat(node.path("builtAt").asText()).isEqualTo(NOW.toString());
        assertThat(node.has("previous")).isFalse();
    }

    @Test
    @DisplayName("第二次切指针把上一代的对象键写进 previous")
    void switchPointerRecordsThePreviousGeneration() {
        PublishedIndexRef first = publisher.publishVersioned(bytes("{\"format\":1,\"gen\":1}"), 1L);
        publisher.switchPointer(first);
        PublishedIndexRef second = publisher.publishVersioned(bytes("{\"format\":1,\"gen\":2}"), 2L);

        publisher.switchPointer(second);

        IndexPointer pointer = publisher.readPointer().orElseThrow();
        assertThat(pointer.gen()).isEqualTo(2L);
        assertThat(pointer.key()).isEqualTo(second.key());
        assertThat(pointer.previous()).isEqualTo(first.key());
    }

    @Test
    @DisplayName("指针缺失时返回空（读路径按 404 处理，不抛异常）")
    void readPointerIsEmptyWhenThePointerObjectIsAbsent() {
        assertThat(publisher.readPointer()).isEmpty();
        assertThat(publisher.currentKey()).isEmpty();
    }

    @Test
    @DisplayName("指针损坏时返回空而不是抛异常（读路径不能变成 5xx）")
    void readPointerTreatsACorruptPointerAsAbsent() {
        storage.put(PluginMarketContract.INDEX_POINTER_KEY, bytes("{not json"));

        assertThat(publisher.readPointer()).isEmpty();
        assertThat(publisher.currentKey()).isEmpty();
    }

    @Test
    @DisplayName("缺 key / gen 的指针按缺失处理")
    void readPointerRejectsAnIncompletePointer() {
        storage.put(PluginMarketContract.INDEX_POINTER_KEY, bytes("{\"format\":1,\"sha256\":\"x\"}"));

        assertThat(publisher.readPointer()).isEmpty();
    }

    @Test
    @DisplayName("readVersioned 原样读回正文；currentKey 跟随指针")
    void readVersionedRoundTripsThePublishedBytes() {
        byte[] body = bytes("{\"format\":1,\"plugins\":[]}");
        PublishedIndexRef ref = publisher.publishVersioned(body, 5L);
        publisher.switchPointer(ref);

        assertThat(publisher.readVersioned(ref.key())).isEqualTo(body);
        assertThat(publisher.currentKey()).contains(ref.key());
    }

    @Test
    @DisplayName("空正文被拒绝（索引不能是 0 字节）")
    void publishVersionedRejectsAnEmptyBody() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> publisher.publishVersioned(new byte[0], 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be empty");
    }

    @Test
    @DisplayName("sha256 是 64 位小写十六进制")
    void sha256HexIsLowercaseHex() {
        assertThat(ObjectStorageIndexPublisher.sha256Hex(bytes("abc")))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    /** 只实现索引发布用到的那几个方法的对象存储桩；同时记录每个键的写入次数。 */
    private static final class InMemoryObjectStorage implements ObjectStorageService {

        private final Map<String, byte[]> objects = new LinkedHashMap<>();
        private final Map<String, Integer> putCounts = new LinkedHashMap<>();

        @Override
        public void putObject(String key, InputStream data, long size, String contentType) {
            try {
                objects.put(key, data.readAllBytes());
                putCounts.merge(key, 1, Integer::sum);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public InputStream getObject(String key) {
            byte[] value = objects.get(key);
            if (value == null) {
                throw new IllegalStateException("missing object: " + key);
            }
            return new ByteArrayInputStream(value);
        }

        @Override
        public void deleteObject(String key) {
            objects.remove(key);
        }

        @Override
        public void deleteObjects(List<String> keys) {
            keys.forEach(objects::remove);
        }

        @Override
        public boolean exists(String key) {
            return objects.containsKey(key);
        }

        @Override
        public ObjectMetadata getMetadata(String key) {
            byte[] value = objects.get(key);
            return value == null ? null : new ObjectMetadata(value.length, "application/json", Instant.EPOCH);
        }

        @Override
        public String generatePresignedUrl(String key, Duration expiry, String downloadFilename) {
            return "https://storage.invalid/" + key;
        }

        void put(String key, byte[] value) {
            objects.put(key, value);
            putCounts.merge(key, 1, Integer::sum);
        }

        byte[] read(String key) {
            return Optional.ofNullable(objects.get(key)).orElseThrow();
        }

        int putCount(String key) {
            return putCounts.getOrDefault(key, 0);
        }

        @SuppressWarnings("unused")
        List<String> keys() {
            return new ArrayList<>(objects.keySet());
        }
    }
}
