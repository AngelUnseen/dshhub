package com.scb.dshhub.infra.plugin.index;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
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
class PluginIndexFileServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private final ObjectMapper objectMapper = new ObjectMapper();

    private InMemoryObjectStorage storage;
    private PluginIndexFileService publisher;

    @BeforeEach
    void setUp() {
        storage = new InMemoryObjectStorage();
        publisher = new PluginIndexFileService(storage, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("写索引文件：版本化正文写到 plugin-index/v{gen:010d}.json，同时切指针，返回 sha256 与字节数")
    void writePluginIndexFileWritesTheVersionedKeyAndSwitchesPointer() {
        byte[] body = "{\"format\":1}".getBytes(StandardCharsets.UTF_8);

        PluginIndexFileRef ref = publisher.writePluginIndexFile(body, 7L);

        assertThat(ref.key()).isEqualTo("plugin-index/v0000000007.json");
        assertThat(ref.gen()).isEqualTo(7L);
        assertThat(ref.size()).isEqualTo(body.length);
        assertThat(ref.sha256()).isEqualTo(PluginIndexFileService.sha256Hex(body));
        assertThat(storage.read("plugin-index/v0000000007.json")).isEqualTo(body);
        assertThat(publisher.readPluginIndexFilePointer()).hasValueSatisfying(pointer -> {
            assertThat(pointer.gen()).isEqualTo(7L);
            assertThat(pointer.key()).isEqualTo(ref.key());
        });
    }

    @Test
    @DisplayName("同一代重复发布相同字节：版本正文只写一次，指针仍切到该版本")
    void writePluginIndexFileNeverOverwritesAnExistingGeneration() {
        byte[] body = "{\"format\":1,\"plugins\":[]}".getBytes(StandardCharsets.UTF_8);

        PluginIndexFileRef first = publisher.writePluginIndexFile(body, 3L);
        PluginIndexFileRef second = publisher.writePluginIndexFile(body, 3L);

        assertThat(storage.read("plugin-index/v0000000003.json")).isEqualTo(body);
        assertThat(storage.putCount("plugin-index/v0000000003.json")).isEqualTo(1);
        assertThat(second.sha256()).isEqualTo(first.sha256());
        assertThat(second.size()).isEqualTo(first.size());
        assertThat(publisher.readPluginIndexFilePointer()).hasValueSatisfying(pointer ->
                assertThat(pointer.key()).isEqualTo("plugin-index/v0000000003.json"));
    }

    @Test
    @DisplayName("同一代已存在不同字节：抛冲突而不是返回新 ref，且不切指针")
    void writePluginIndexFileRejectsDifferentBytesForTheSameGeneration() {
        byte[] stored = "{\"format\":1,\"metadata\":{\"categories\":[]}}".getBytes(StandardCharsets.UTF_8);
        byte[] incoming = "{\"format\":1,\"metadata\":{\"categories\":{}}}".getBytes(StandardCharsets.UTF_8);
        storage.put("plugin-index/v0000000003.json", stored);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> publisher.writePluginIndexFile(incoming, 3L))
                .isInstanceOf(IndexGenerationConflictException.class)
                .hasMessageContaining("plugin-index/v0000000003.json")
                .hasMessageContaining(PluginIndexFileService.sha256Hex(stored));

        assertThat(storage.read("plugin-index/v0000000003.json")).isEqualTo(stored);
        assertThat(storage.putCount("plugin-index/v0000000003.json")).isEqualTo(1);
        assertThat(storage.putCount(PluginMarketContract.INDEX_POINTER_KEY)).isZero();
        assertThat(publisher.readPluginIndexFilePointer()).isEmpty();
    }

    @Test
    @DisplayName("指针写入 7 个字段；首代没有 previous")
    void writePluginIndexFileWritesEveryPointerFieldWithoutPreviousOnTheFirstGeneration() throws IOException {
        PluginIndexFileRef ref = publisher.writePluginIndexFile(bytes("{\"format\":1}"), 1L);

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
    @DisplayName("第二次发布把上一代的对象键写进 previous")
    void writePluginIndexFileRecordsThePreviousGeneration() {
        PluginIndexFileRef first = publisher.writePluginIndexFile(bytes("{\"format\":1,\"gen\":1}"), 1L);
        PluginIndexFileRef second = publisher.writePluginIndexFile(bytes("{\"format\":1,\"gen\":2}"), 2L);

        PluginIndexFilePointer pointer = publisher.readPluginIndexFilePointer().orElseThrow();
        assertThat(pointer.gen()).isEqualTo(2L);
        assertThat(pointer.key()).isEqualTo(second.key());
        assertThat(pointer.previous()).isEqualTo(first.key());
    }

    @Test
    @DisplayName("指针缺失时返回空（读路径按 404 处理，不抛异常）")
    void readPluginIndexFilePointerIsEmptyWhenThePointerObjectIsAbsent() {
        assertThat(publisher.readPluginIndexFilePointer()).isEmpty();
    }

    @Test
    @DisplayName("指针损坏时返回空而不是抛异常（读路径不能变成 5xx）")
    void readPluginIndexFilePointerTreatsACorruptPointerAsAbsent() {
        storage.put(PluginMarketContract.INDEX_POINTER_KEY, bytes("{not json"));

        assertThat(publisher.readPluginIndexFilePointer()).isEmpty();
    }

    @Test
    @DisplayName("缺 key / gen 的指针按缺失处理")
    void readPluginIndexFilePointerRejectsAnIncompletePointer() {
        storage.put(PluginMarketContract.INDEX_POINTER_KEY, bytes("{\"format\":1,\"sha256\":\"x\"}"));

        assertThat(publisher.readPluginIndexFilePointer()).isEmpty();
    }

    @Test
    @DisplayName("readPluginIndexFile 按指针原样读回正文")
    void readPluginIndexFileRoundTripsThePublishedBytes() {
        byte[] body = bytes("{\"format\":1,\"plugins\":[]}");
        PluginIndexFileRef ref = publisher.writePluginIndexFile(body, 5L);

        PluginIndexFilePointer pointer = publisher.readPluginIndexFilePointer().orElseThrow();
        assertThat(pointer.key()).isEqualTo(ref.key());
        assertThat(publisher.readPluginIndexFile(pointer)).isEqualTo(body);
    }

    @Test
    @DisplayName("空正文被拒绝（索引不能是 0 字节），且不写指针")
    void writePluginIndexFileRejectsAnEmptyBody() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> publisher.writePluginIndexFile(new byte[0], 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be empty");
        assertThat(storage.putCount(PluginMarketContract.INDEX_POINTER_KEY)).isZero();
    }

    @Test
    @DisplayName("readPluginIndexFile 拒绝空指针或空 key")
    void readPluginIndexFileRejectsAMissingPointerOrKey() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> publisher.readPluginIndexFile(null))
                .isInstanceOf(IllegalArgumentException.class);

        PluginIndexFilePointer blankKey = new PluginIndexFilePointer(PluginMarketContract.PLUGIN_INDEX_FORMAT, 1L, " ",
                "sha", 1L, NOW, null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> publisher.readPluginIndexFile(blankKey))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("sha256 是 64 位小写十六进制")
    void sha256HexIsLowercaseHex() {
        assertThat(PluginIndexFileService.sha256Hex(bytes("abc")))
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
