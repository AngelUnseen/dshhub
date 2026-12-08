package com.scb.dshhub.domain.plugin.index;

import static org.assertj.core.api.Assertions.assertThat;

import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 白名单 writer 的契约（design §8.4 第 11 / 17 条）。
 *
 * <p>三条断言都不能靠"看一眼 JSON 对不对"，必须钉死行为：
 * 未声明的字段结构上进不来、缺省是整键省略而不是 {@code null}、指针 7 字段顺序固定。
 */
class IndexDocumentWriterTest {

    private final IndexDocumentWriter writer = new IndexDocumentWriter();

    @Test
    @DisplayName("完整文档：所有白名单字段都被写出，且不含 null")
    void writesEveryWhitelistedFieldWithoutNulls() {
        DshIndexDocument document = new DshIndexDocument(
                PluginMarketContract.PLUGIN_INDEX_FORMAT,
                LocalizedText.of("示例站 插件市场", "Example Plugin Market", null, null),
                LocalizedText.of("一句话介绍", "One-liner", null, null),
                List.of(new DshIndexCategory("devtools", LocalizedText.of("开发工具", "Devtools", null, null))),
                List.of(new DshIndexPlugin(
                        "0123456789abcdef",
                        "@team/bar",
                        LocalizedText.of("条形", "Bar", null, null),
                        LocalizedText.of("简介", "Summary", null, null),
                        "icons/0123456789abcdef.svg",
                        "作者",
                        "https://hub.example.com/plugins/team/bar",
                        "https://git.example.com/team/bar.git",
                        "devtools",
                        List.of(new DshIndexVersion("1.2.3", 1_800_000_000L, ">=1.0.0",
                                DshIndexSource.npm("https://npm.example.com"))))));

        String json = new String(writer.write(document), StandardCharsets.UTF_8);

        assertThat(json)
                .contains("\"format\":1")
                .contains("\"title\":{")
                .contains("\"en\":\"Example Plugin Market\"")
                .contains("\"metadata\":{\"categories\":{")
                .contains("\"devtools\":{\"title\":{")
                .contains("\"name\":\"@team/bar\"")
                .contains("\"icon\":\"icons/0123456789abcdef.svg\"")
                .contains("\"homepage\":\"https://hub.example.com/plugins/team/bar\"")
                .contains("\"repository\":{\"url\":\"https://git.example.com/team/bar.git\"}")
                .contains("\"metadata\":{\"category\":\"devtools\"}")
                .contains("\"publishTimestamp\":1800000000")
                .contains("\"engines\":{\"dsh\":\">=1.0.0\"}")
                // 来源收敛：索引里不得出现任何 git 安装方式（§8.1.1）。
                .contains("\"source\":{\"type\":\"npm\",\"registry\":\"https://npm.example.com\"}")
                .doesNotContain("\"type\":\"git\"")
                .doesNotContain("\"commit\"");
        assertThat(json).doesNotContain("null");
        assertThat(json).doesNotContain("\"zip\"");
        assertThat(json).doesNotContain("\"folder\"");
    }

    @Test
    @DisplayName("缺省字段整键省略：description / icon / author / category / engines / repository")
    void omitsAbsentKeysInsteadOfWritingNull() {
        DshIndexDocument document = new DshIndexDocument(
                PluginMarketContract.PLUGIN_INDEX_FORMAT,
                LocalizedText.enOnly("Market"),
                null,
                List.of(),
                List.of(new DshIndexPlugin("0123456789abcdef", "bar", LocalizedText.enOnly("Bar"),
                        null, null, null, "https://hub.example.com/plugins/team/bar", null, null,
                        List.of(new DshIndexVersion("1.0.0", 1_800_000_000L, null,
                                DshIndexSource.npm("https://npm.example.com"))))));

        String json = new String(writer.write(document), StandardCharsets.UTF_8);

        assertThat(json).doesNotContain("\"description\"");
        assertThat(json).doesNotContain("\"icon\"");
        assertThat(json).doesNotContain("\"author\"");
        assertThat(json).doesNotContain("\"repository\"");
        assertThat(json).doesNotContain("\"category\"");
        assertThat(json).doesNotContain("\"engines\"");
        // 词表为空时 categories 输出空对象，不省略该键（数组会被官方 parser 整份拒绝）。
        assertThat(json).contains("\"categories\":{}");
        // npm 来源只写 registry，不写 git 字段。
        assertThat(json).contains("\"source\":{\"type\":\"npm\",\"registry\":\"https://npm.example.com\"}");
        assertThat(json).doesNotContain("\"commit\"");
    }

    @Test
    @DisplayName("指针 writer：7 字段按冻结顺序写出，首代省略 previous")
    void writesPointerFieldsInFrozenOrder() {
        byte[] withPrevious = new IndexPointerWriter().write(new IndexPointer(1, 42,
                "dsh/index/v0000000042.json", "9f2c", 182734,
                Instant.parse("2026-11-25T10:12:31Z"), "dsh/index/v0000000041.json"));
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
        assertThat(json).contains("\"previous\":\"dsh/index/v0000000041.json\"");

        String first = new String(new IndexPointerWriter().write(new IndexPointer(1, 1,
                "dsh/index/v0000000001.json", "abc", 10, Instant.parse("2026-11-25T10:12:31Z"), null)),
                StandardCharsets.UTF_8);
        assertThat(first).doesNotContain("\"previous\"");
        assertThat(first).doesNotContain("null");
    }

    @Test
    @DisplayName("相同输入产出逐字节相同的 JSON（ETag / 审计比对的前提）")
    void isDeterministic() {
        DshIndexDocument document = new DshIndexDocument(1, LocalizedText.enOnly("Market"), null,
                List.of(), List.of());
        assertThat(writer.write(document)).isEqualTo(writer.write(document));
    }

    @Test
    @DisplayName("S26 ③（v2.20 ②）：索引字节里不含任何披露键（官方协议没有这些字段，多写会让整份索引被拒）")
    void indexBytesCarryNoDisclosureKeys() {
        DshIndexDocument document = new DshIndexDocument(
                PluginMarketContract.PLUGIN_INDEX_FORMAT,
                LocalizedText.of("示例站 插件市场", "Example Plugin Market", null, null),
                LocalizedText.of("一句话介绍", "One-liner", null, null),
                List.of(new DshIndexCategory("devtools", LocalizedText.of("开发工具", "Devtools", null, null))),
                List.of(new DshIndexPlugin(
                        "0123456789abcdef",
                        "@team/bar",
                        LocalizedText.of("条形", "Bar", null, null),
                        LocalizedText.of("简介", "Summary", null, null),
                        "icons/0123456789abcdef.svg",
                        "作者",
                        "https://hub.example.com/plugins/team/bar",
                        "https://git.example.com/team/bar.git",
                        "devtools",
                        List.of(new DshIndexVersion("1.2.3", 1_800_000_000L, ">=1.0.0",
                                DshIndexSource.npm("https://npm.example.com"))))));

        String json = new String(writer.write(document), StandardCharsets.UTF_8);
        String lower = json.toLowerCase();

        // 裁决 / 能力 / 红线 / 证据 / 摘要 / 扫描器版本 / 免责：一个都不能被序列化出来。
        assertThat(lower)
                .doesNotContain("verdict")
                .doesNotContain("capabilit")
                .doesNotContain("redline")
                .doesNotContain("red_line")
                .doesNotContain("evidence")
                .doesNotContain("toolversion")
                .doesNotContain("scannedat")
                .doesNotContain("disclaimer")
                .doesNotContain("snippet");
        // 中文披露词同样不得进入字节（白名单 writer 保证结构上不可能，这里钉住行为）。
        assertThat(json)
                .doesNotContain("未检出")
                .doesNotContain("需确认")
                .doesNotContain("有红线")
                .doesNotContain("免责");
        // 浏览数也不属于索引字段（PRD §10：view 只落库）。
        assertThat(lower).doesNotContain("viewcount");
    }
}
