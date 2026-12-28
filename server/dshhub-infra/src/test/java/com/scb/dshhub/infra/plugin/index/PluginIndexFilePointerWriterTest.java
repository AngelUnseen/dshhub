package com.scb.dshhub.infra.plugin.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@code plugin-index/current.json} 指针 writer 的字段顺序与首代省略契约（design §8.4）。 */
class PluginIndexFilePointerWriterTest {

    @Test
    @DisplayName("指针 writer：7 字段按冻结顺序写出，首代省略 previous")
    void writesPointerFieldsInFrozenOrder() {
        byte[] withPrevious = new PluginIndexFilePointerWriter().write(new PluginIndexFilePointer(1, 42,
                "plugin-index/v0000000042.json", "9f2c", 182734,
                Instant.parse("2026-11-25T10:12:31Z"), "plugin-index/v0000000041.json"));
        String json = new String(withPrevious, StandardCharsets.UTF_8);
        int format = json.indexOf("\"format\"");
        int gen = json.indexOf("\"gen\"");
        int key = json.indexOf("\"key\"");
        int sha = json.indexOf("\"sha256\"");
        int size = json.indexOf("\"size\"");
        int builtAt = json.indexOf("\"builtAt\"");
        int previous = json.indexOf("\"previous\"");
        assertThat(new int[]{format, gen, key, sha, size, builtAt, previous}).isSorted();
        assertThat(json).contains("\"builtAt\":\"2026-11-25T10:12:31Z\"");
        assertThat(json).contains("\"previous\":\"plugin-index/v0000000041.json\"");

        String first = new String(new PluginIndexFilePointerWriter().write(new PluginIndexFilePointer(1, 1,
                "plugin-index/v0000000001.json", "abc", 10, Instant.parse("2026-11-25T10:12:31Z"), null)),
                StandardCharsets.UTF_8);
        assertThat(first).doesNotContain("\"previous\"");
        assertThat(first).doesNotContain("null");
    }
}
