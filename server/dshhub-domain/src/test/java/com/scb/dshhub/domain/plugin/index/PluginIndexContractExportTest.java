package com.scb.dshhub.domain.plugin.index;

import static org.assertj.core.api.Assertions.assertThat;

import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * 把 {@link IndexDocumentWriter} 的<b>真实字节</b>导出到固定路径，供官方 DSH 校验库校验
 * （design §8.5 的 contract gate）。
 *
 * <p>为什么需要一个"导出"测试而不是在 Java 断言 JSON 文本：索引合规的最终裁判是官方
 * {@code parseMarketIndex}。手写的文本断言与 shell fixture 都可能和 writer 一起错，
 * 只有"writer 的字节 → 官方 parser"这条链能证明合规。断言在 Node 侧（
 * {@code scripts/plugin-index-verify.mjs}），本类只负责产出。
 *
 * <p>输出：{@code target/plugin-index-contract/index.json}（{@code make plugin-index-contract-check}）。
 * 字段覆盖面刻意取全集：2 个标签、2 个插件、每插件 2 个版本，含
 * {@code icon} / {@code homepage} / {@code repository} / {@code metadata.category} / {@code engines.dsh}。
 */
@Tag("contract")
class PluginIndexContractExportTest {

    /** 与 {@code make plugin-index-contract-check} 约定的固定路径（相对模块目录）。 */
    static final Path OUTPUT = Path.of("target", "plugin-index-contract", "index.json");

    @Test
    @DisplayName("导出 writer 真实字节，供官方 parser 校验")
    void exportsWriterBytesForTheOfficialParser() throws IOException {
        DshIndexDocument document = sampleDocument();

        byte[] json = new IndexDocumentWriter().write(document);
        Files.createDirectories(OUTPUT.getParent());
        Files.write(OUTPUT, json);

        // 只做最基本的自检：导出动作真的发生了，内容不是空壳。合规性判定交给 Node 侧。
        assertThat(json).isNotEmpty();
        assertThat(OUTPUT).exists();
    }

    /**
     * 一份字段齐全的样本。刻意不用任何 {@code null}：导出物必须是"最完整的合法形态"，
     * 否则 parser 的字段覆盖会打折（缺键的路径另有单元测试钉住）。
     */
    static DshIndexDocument sampleDocument() {
        return new DshIndexDocument(
                PluginMarketContract.PLUGIN_INDEX_FORMAT,
                LocalizedText.of("示例站 插件市场", "Example Plugin Market", null, null),
                LocalizedText.of("内部插件市场", "Internal plugin market", null, null),
                List.of(
                        new DshIndexCategory("dev-tools",
                                LocalizedText.of("开发工具", "Dev tools", null, null)),
                        new DshIndexCategory("data",
                                LocalizedText.of("数据处理", "Data", null, null))),
                List.of(
                        new DshIndexPlugin(
                                "0123456789abcdef",
                                "@team/alpha",
                                LocalizedText.of("阿尔法", "Alpha", null, null),
                                LocalizedText.of("第一个插件", "The first plugin", null, null),
                                "../plugin-avatars/3/0c981653-eb38-4f21-9a01-000000000001.svg",
                                "Team A",
                                "https://hub.example.com/plugins/team/alpha",
                                "https://git.example.com/team/alpha.git",
                                "dev-tools",
                                List.of(
                                        new DshIndexVersion("1.2.0", 1_800_000_100L, ">=1.0.0",
                                                DshIndexSource.npm("https://npm.example.com/repository/npm/")),
                                        new DshIndexVersion("1.1.0", 1_800_000_000L, ">=1.0.0",
                                                DshIndexSource.npm("https://npm.example.com/repository/npm/")))),
                        new DshIndexPlugin(
                                "fedcba9876543210",
                                "@team/beta",
                                LocalizedText.of("贝塔", "Beta", null, null),
                                LocalizedText.of("第二个插件", "The second plugin", null, null),
                                "../plugin-avatars/4/0c981653-eb38-4f21-9a01-000000000002.png",
                                "Team B",
                                "https://hub.example.com/plugins/team/beta",
                                "https://git.example.com/team/beta.git",
                                "data",
                                List.of(
                                        new DshIndexVersion("2.0.0", 1_800_000_200L, ">=0.9.0",
                                                DshIndexSource.npm("https://npm.example.com/repository/npm/")),
                                        new DshIndexVersion("1.0.0", 1_799_999_000L, ">=0.9.0",
                                                DshIndexSource.npm("https://npm.example.com/repository/npm/"))))));
    }
}
