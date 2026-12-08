package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.source.DistributionSource;
import com.scb.dshhub.domain.plugin.source.ProbeContext;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * design §8.4 的 18 条强校验逐条落地：每条都要有一条能"故意做错就红"的断言。
 *
 * <p>为什么逐条写：18 条里没有一条是装饰。第 4/14 条防重复、第 7/16 条防来源漂移、
 * 第 11/17 条防 {@code null} 与上传方式泄漏、第 12 条防体积爆掉 DSH 的 128 MiB 上限。
 * 只测"正常索引能过"等于一条都没测。
 */
class PluginIndexValidatorTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-25T10:00:00Z"), ZoneOffset.UTC);
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    private static final long PUBLISHED_AT = 1_700_000_000L;

    private final PluginPublicUrlBuilder urls = new PluginPublicUrlBuilder("https://hub.example.com", "/");
    private final PluginIndexAssembler assembler = new PluginIndexAssembler(
            (packageName, version, ctx) -> new DistributionSource.Npm("https://npm.example.com", "bar", "1.0.0"), urls, CLOCK);

    private static ProbeContext ctx() {
        return new ProbeContext(Duration.ofSeconds(20), 8, CLOCK);
    }

    private static LocalizedText title() {
        return LocalizedText.enOnly("Market");
    }

    private static void publish(PluginVersion version) {
        int attempt = version.beginScan();
        version.attachScanReport(1L, PluginScanVerdict.CLEAR);
        version.finishScan(attempt, false);
        version.markPublished(Instant.ofEpochSecond(PUBLISHED_AT));
    }

    private static DshIndexVersion version(String value, Long timestamp, DshIndexSource source) {
        return new DshIndexVersion(value, timestamp, null, source);
    }

    private static DshIndexSource npm() {
        return DshIndexSource.npm("https://npm.example.com");
    }

    private static DshIndexPlugin plugin(String pluginKey, String name, String homepage) {
        return new DshIndexPlugin(pluginKey, name, LocalizedText.enOnly(name), null,
                "icons/" + pluginKey + ".svg", null, homepage, null, null,
                List.of(version("1.0.0", PUBLISHED_AT, npm())));
    }

    private static DshIndexDocument document(DshIndexPlugin... plugins) {
        return new DshIndexDocument(1, title(), null, List.of(), List.of(plugins));
    }

    private static List<Integer> rules(List<IndexValidationError> errors) {
        return errors.stream().map(IndexValidationError::rule).toList();
    }

    @Test
    @DisplayName("1. JSON 必须可被严格解析（无重复 key、无尾逗号）")
    void rule1_strictJson() {
        assertThat(rules(assembler.validateSerialized("{\"format\":1,}".getBytes(StandardCharsets.UTF_8),
                PluginMarketContract.INDEX_MAX_BYTES))).contains(1);
        assertThat(rules(assembler.validateSerialized(
                "{\"format\":1,\"format\":2}".getBytes(StandardCharsets.UTF_8),
                PluginMarketContract.INDEX_MAX_BYTES))).contains(1);
    }

    @Test
    @DisplayName("2. format 必须是 1")
    void rule2_format() {
        DshIndexDocument wrong = new DshIndexDocument(2, title(), null, List.of(),
                List.of(plugin("0123456789abcdef", "bar", "https://hub.example.com/plugins/team/bar")));
        assertThat(rules(assembler.validate(wrong))).contains(2);
    }

    @Test
    @DisplayName("3. title.en 必须是非空字符串")
    void rule3_titleEnglish() {
        DshIndexDocument wrong = new DshIndexDocument(1, new LocalizedText("只有中文", null, null, null),
                null, List.of(), List.of());
        assertThat(rules(assembler.validate(wrong))).contains(3);
    }

    @Test
    @DisplayName("4. plugins[].name 全索引唯一")
    void rule4_uniqueName() {
        DshIndexDocument wrong = document(
                plugin("0123456789abcdef", "bar", "https://hub.example.com/plugins/team/bar"),
                plugin("fedcba9876543210", "bar", "https://hub.example.com/plugins/team/bar2"));
        assertThat(rules(assembler.validate(wrong))).contains(4);
    }

    @Test
    @DisplayName("5. 包名必须是合法 npm 包名（支持 scoped）")
    void rule5_packageNamePattern() {
        assertThat(rules(assembler.validate(document(
                plugin("0123456789abcdef", "Bad Name", "https://hub.example.com/plugins/team/bar")))))
                .contains(5);
        // scoped 包名合法：不应命中第 5 条。
        assertThat(rules(assembler.validate(document(
                plugin("0123456789abcdef", "@team/bar", "https://hub.example.com/plugins/team/bar")))))
                .doesNotContain(5);
    }

    @Test
    @DisplayName("6. versions 非空且每个 version 是精确 SemVer")
    void rule6_versionsNonEmptyAndSemver() {
        DshIndexPlugin empty = new DshIndexPlugin("0123456789abcdef", "bar",
                LocalizedText.enOnly("Bar"), null, null, null,
                "https://hub.example.com/plugins/team/bar", null, null, List.of());
        assertThat(rules(assembler.validate(document(empty)))).contains(6);

        DshIndexPlugin range = new DshIndexPlugin("0123456789abcdef", "bar",
                LocalizedText.enOnly("Bar"), null, null, null,
                "https://hub.example.com/plugins/team/bar", null, null,
                List.of(version("^1.0.0", PUBLISHED_AT, npm())));
        assertThat(rules(assembler.validate(document(range)))).contains(6);
    }

    @Test
    @DisplayName("7. source 字段自洽：npm 必须有 registry；git 已不是合法 type")
    void rule7_sourceCoherence() {
        DshIndexPlugin npmWithoutRegistry = new DshIndexPlugin("0123456789abcdef", "bar",
                LocalizedText.enOnly("Bar"), null, null, null,
                "https://hub.example.com/plugins/team/bar", null, null,
                List.of(version("1.0.0", PUBLISHED_AT, DshIndexSource.npm(null))));
        assertThat(rules(assembler.validate(document(npmWithoutRegistry)))).contains(7);

        // 来源收敛：四种提交来源统一写 npm，索引里出现 "git" 就是构建错误，而不是合法分支。
        DshIndexPlugin gitTyped = new DshIndexPlugin("0123456789abcdef", "bar",
                LocalizedText.enOnly("Bar"), null, null, null,
                "https://hub.example.com/plugins/team/bar", null, null,
                List.of(version("1.0.0", PUBLISHED_AT,
                        new DshIndexSource("git", "https://git.example.com/bar.git"))));
        assertThat(rules(assembler.validate(document(gitTyped)))).contains(7);
    }

    @Test
    @DisplayName("8. publishTimestamp 正整数且不晚于 now + 300")
    void rule8_publishTimestamp() {
        DshIndexPlugin zero = new DshIndexPlugin("0123456789abcdef", "bar",
                LocalizedText.enOnly("Bar"), null, null, null,
                "https://hub.example.com/plugins/team/bar", null, null,
                List.of(version("1.0.0", 0L, npm())));
        assertThat(rules(assembler.validate(document(zero)))).contains(8);

        DshIndexPlugin future = new DshIndexPlugin("0123456789abcdef", "bar",
                LocalizedText.enOnly("Bar"), null, null, null,
                "https://hub.example.com/plugins/team/bar", null, null,
                List.of(version("1.0.0", Instant.now(CLOCK).getEpochSecond() + 3600, npm())));
        assertThat(rules(assembler.validate(document(future)))).contains(8);
    }

    @Test
    @DisplayName("9. LocalizedText 结构合法：有值就必须有 en")
    void rule9_localizedText() {
        DshIndexPlugin descriptionWithoutEnglish = new DshIndexPlugin("0123456789abcdef", "bar",
                LocalizedText.enOnly("Bar"), new LocalizedText("只有中文", null, null, null),
                null, null, "https://hub.example.com/plugins/team/bar", null, null,
                List.of(version("1.0.0", PUBLISHED_AT, npm())));
        assertThat(rules(assembler.validate(document(descriptionWithoutEnglish)))).contains(9);
    }

    @Test
    @DisplayName("10. icon 必须是 icons/{16 hex}.{ext}")
    void rule10_iconPath() {
        DshIndexPlugin badIcon = new DshIndexPlugin("0123456789abcdef", "bar",
                LocalizedText.enOnly("Bar"), null, "https://cdn.example.com/icon.png",
                null, "https://hub.example.com/plugins/team/bar", null, null,
                List.of(version("1.0.0", PUBLISHED_AT, npm())));
        assertThat(rules(assembler.validate(document(badIcon)))).contains(10);
    }

    @Test
    @DisplayName("11. 序列化后不允许出现 null")
    void rule11_noNull() {
        byte[] json = "{\"format\":1,\"title\":{\"en\":\"x\"},\"icon\":null,\"plugins\":[]}"
                .getBytes(StandardCharsets.UTF_8);
        assertThat(rules(assembler.validateSerialized(json, PluginMarketContract.INDEX_MAX_BYTES)))
                .contains(11);
    }

    @Test
    @DisplayName("12. 总字节数不得超过上限")
    void rule12_maxBytes() {
        byte[] json = "{\"format\":1}".getBytes(StandardCharsets.UTF_8);
        assertThat(rules(assembler.validateSerialized(json, 4))).contains(12);
    }

    @Test
    @DisplayName("13. homepage 必须是绝对 URL 且带 base path")
    void rule13_homepage() {
        assertThat(rules(assembler.validate(document(
                plugin("0123456789abcdef", "bar", "/plugins/team/bar"))))).contains(13);
    }

    @Test
    @DisplayName("13b. base path 按 URI 段边界判定：同名 host 段不得让非法 homepage 假通过")
    void rule13_basePathIsMatchedByPathSegmentNotBySubstring() {
        // 回归：basePath=/hub 时，"hub.example.com" 本身就 contains("/hub")，
        // 于是 /plugins/... 这种根本没带子路径的 URL 会被 contains 判成合法。
        PluginPublicUrlBuilder hubUrls = new PluginPublicUrlBuilder("https://hub.example.com", "/hub");
        PluginIndexAssembler hubAssembler = new PluginIndexAssembler(
                (packageName, version, ctx) -> new DistributionSource.Npm("https://npm.example.com", "bar", "1.0.0"), hubUrls, CLOCK);

        String key = "0123456789abcdef";
        // ① host 与配置一致，但路径里根本没有 /hub 段 → 必须失败
        assertThat(rules(hubAssembler.validate(document(
                plugin(key, "bar", "https://hub.example.com/plugins/team/bar")))))
                .as("/hub 只出现在 host 里，不能算带子路径").contains(13);
        // ② 路径前缀是 /hubx，不属于 /hub 的子路径 → 必须失败
        assertThat(rules(hubAssembler.validate(document(
                plugin(key, "bar", "https://hub.example.com/hubx/plugins/team/bar")))))
                .as("/hubx 不是 /hub 的子路径").contains(13);
        assertThat(rules(hubAssembler.validate(document(
                plugin(key, "bar", "https://x.example.com/hubx/plugins/team/bar")))))
                .as("host 不同且路径只是 /hubx").contains(13);
        // ③ host 相同但域名不同 → 必须失败
        assertThat(rules(hubAssembler.validate(document(
                plugin(key, "bar", "https://other.example.com/hub/plugins/team/bar")))))
                .as("homepage 必须指向本站").contains(13);
        // ④ 真的带 /hub 段 → 通过
        assertThat(rules(hubAssembler.validate(document(
                plugin(key, "bar", "https://hub.example.com/hub/plugins/team/bar")))))
                .as("合法子路径部署").doesNotContain(13);
    }

    @Test
    @DisplayName("13c. 缺 dshhub.public.base-url → 构建失败(V13)，不是裸 NullPointerException")
    void rule13_missingPublicBaseUrlFailsWithValidationCode() {
        PluginIndexAssembler unconfigured = new PluginIndexAssembler(
                (packageName, version, ctx) -> new DistributionSource.Npm("https://npm.example.com", "bar", "1.0.0"),
                new PluginPublicUrlBuilder(null, ""), CLOCK);
        Plugin plugin = new Plugin(1L, "bar", "bar", "author-1", PluginVisibility.PUBLIC);
        plugin.pointToLatestVersion(1L);
        PluginVersion entity = new PluginVersion(1L, "1.0.0", PluginSourceType.GIT,
                PluginSubmitSource.FOLDER, "author-1");
        publish(entity);
        PluginIndexEntry entry = new PluginIndexEntry(plugin, "team", "团队", "作者甲", null, null,
                List.of(PluginIndexVersionRow.of(entity)));

        try {
            unconfigured.build(new PluginIndexInput(title(), null, List.of(), List.of(entry)), ctx(),
                    PluginMarketContract.INDEX_MAX_BYTES);
            org.junit.jupiter.api.Assertions.fail("expected a build failure carrying V13");
        } catch (LocalizedDomainException e) {
            // 条号必须可定位（V13），而不是被 worker 兜成一条无条号的失败文案。
            List<IndexValidationError> violations = IndexValidationError.violationsOf(e);
            assertThat(rules(violations)).contains(13);
            assertThat(violations.get(0).toChinesePhrase()).isEqualTo("详情页 URL 非法");
        }
    }

    @Test
    @DisplayName("14. 同一索引内 pluginKey 唯一")
    void rule14_uniquePluginKey() {
        DshIndexDocument wrong = document(
                plugin("0123456789abcdef", "bar", "https://hub.example.com/plugins/team/bar"),
                plugin("0123456789abcdef", "baz", "https://hub.example.com/plugins/team/baz"));
        assertThat(rules(assembler.validate(wrong))).contains(14);
    }

    @Test
    @DisplayName("15. 版本指纹与最新成功报告不一致 → 构建失败")
    void rule15_sha512Mismatch() {
        Plugin plugin = new Plugin(1L, "bar", "bar", "author-1", PluginVisibility.PUBLIC);
        plugin.pointToLatestVersion(1L);
        PluginVersion entity = new PluginVersion(1L, "1.0.0", PluginSourceType.GIT,
                PluginSubmitSource.FOLDER, "author-1");
        entity.setSha512("recorded-sha512");
        publish(entity);
        PluginIndexEntry entry = new PluginIndexEntry(plugin, "team", "团队", "作者甲", null, null,
                List.of(new PluginIndexVersionRow(entity, "different-sha512")));

        try {
            assembler.assemble(new PluginIndexInput(title(), null, List.of(), List.of(entry)), ctx());
            org.junit.jupiter.api.Assertions.fail("expected a build failure carrying V15");
        } catch (LocalizedDomainException e) {
            assertThat(rules(IndexValidationError.violationsOf(e))).contains(15);
        }
    }

    @Test
    @DisplayName("16. 来源不可解析（Unavailable）→ 构建失败，不写占位、不降级")
    void rule16_sourceResolved() {
        PluginIndexAssembler failing = new PluginIndexAssembler(
                (packageName, version, ctx) -> new DistributionSource.Unavailable("NOT_PUBLISHED"), urls, CLOCK);
        Plugin plugin = new Plugin(1L, "bar", "bar", "author-1", PluginVisibility.PUBLIC);
        plugin.pointToLatestVersion(1L);
        PluginVersion entity = new PluginVersion(1L, "1.0.0", PluginSourceType.GIT,
                PluginSubmitSource.FOLDER, "author-1");
        publish(entity);
        PluginIndexEntry entry = new PluginIndexEntry(plugin, "team", "团队", "作者甲", null, null,
                List.of(PluginIndexVersionRow.of(entity)));

        try {
            failing.assemble(new PluginIndexInput(title(), null, List.of(), List.of(entry)), ctx());
            org.junit.jupiter.api.Assertions.fail("expected a build failure carrying V16");
        } catch (LocalizedDomainException e) {
            assertThat(rules(IndexValidationError.violationsOf(e))).contains(16);
        }
    }

    @Test
    @DisplayName("17. 索引字节不得出现上传方式（zip / folder）")
    void rule17_noUploadSourceLeak() {
        byte[] json = "{\"format\":1,\"title\":{\"en\":\"x\"},\"plugins\":[],\"submissionSource\":\"zip\"}"
                .getBytes(StandardCharsets.UTF_8);
        assertThat(rules(assembler.validateSerialized(json, PluginMarketContract.INDEX_MAX_BYTES)))
                .contains(17);
        byte[] folderJson = "{\"format\":1,\"title\":{\"en\":\"x\"},\"s\":\"folder\"}"
                .getBytes(StandardCharsets.UTF_8);
        assertThat(rules(assembler.validateSerialized(folderJson, PluginMarketContract.INDEX_MAX_BYTES)))
                .contains(17);
    }

    @Test
    @DisplayName("18a. categories 的 id 重复 → V18（字节层只会表现成 JSON 重复键，定位不到根因）")
    void rule18_duplicateCategoryId() {
        DshIndexDocument wrong = new DshIndexDocument(1, title(), null,
                List.of(new DshIndexCategory("dev-tools", LocalizedText.enOnly("Dev tools")),
                        new DshIndexCategory("dev-tools", LocalizedText.enOnly("Dev tools again"))),
                List.of(plugin("0123456789abcdef", "bar", "https://hub.example.com/plugins/team/bar")));
        assertThat(rules(assembler.validate(wrong))).contains(18);
    }

    @Test
    @DisplayName("18b. categories 的 id 不是合法 slug → V18")
    void rule18_invalidCategoryId() {
        DshIndexDocument wrong = new DshIndexDocument(1, title(), null,
                List.of(new DshIndexCategory("Dev Tools", LocalizedText.enOnly("Dev tools"))),
                List.of(plugin("0123456789abcdef", "bar", "https://hub.example.com/plugins/team/bar")));
        assertThat(rules(assembler.validate(wrong))).contains(18);
    }

    @Test
    @DisplayName("18c. metadata.category 引用词表里没有的 id → V18（官方 parser 会整份拒绝，不是跳过该插件）")
    void rule18_undeclaredCategoryReference() {
        DshIndexPlugin referenced = new DshIndexPlugin("0123456789abcdef", "bar",
                LocalizedText.enOnly("Bar"), null, null, null,
                "https://hub.example.com/plugins/team/bar", null, "hidden-label",
                List.of(version("1.0.0", PUBLISHED_AT, npm())));
        DshIndexDocument wrong = new DshIndexDocument(1, title(), null,
                List.of(new DshIndexCategory("dev-tools", LocalizedText.enOnly("Dev tools"))),
                List.of(referenced));
        assertThat(assembler.validate(wrong))
                .anySatisfy(error -> {
                    assertThat(error.rule()).isEqualTo(18);
                    assertThat(error.code()).isEqualTo("CATEGORY_UNDECLARED");
                });

        // 引用命中词表 → 不应命中第 18 条。
        DshIndexPlugin declared = new DshIndexPlugin("0123456789abcdef", "bar",
                LocalizedText.enOnly("Bar"), null, null, null,
                "https://hub.example.com/plugins/team/bar", null, "dev-tools",
                List.of(version("1.0.0", PUBLISHED_AT, npm())));
        assertThat(rules(assembler.validate(new DshIndexDocument(1, title(), null,
                List.of(new DshIndexCategory("dev-tools", LocalizedText.enOnly("Dev tools"))),
                List.of(declared))))).doesNotContain(18);
    }

    @Test
    @DisplayName("全部通过的索引：validate 与 validateSerialized 都为空")
    void passesForAValidDocument() {
        DshIndexDocument valid = document(
                plugin("0123456789abcdef", "bar", "https://hub.example.com/plugins/team/bar"));
        assertThat(assembler.validate(valid)).isEmpty();
        assertThat(assembler.validateSerialized(assembler.serialize(valid),
                PluginMarketContract.INDEX_MAX_BYTES)).isEmpty();
    }
}
