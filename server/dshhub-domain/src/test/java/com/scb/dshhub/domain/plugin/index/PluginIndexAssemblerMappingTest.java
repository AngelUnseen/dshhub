package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.shared.exception.DomainInternalException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.source.DistributionSource;
import com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver;
import com.scb.dshhub.domain.plugin.source.ProbeContext;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 字段映射（design §8.1 表格）逐行落地。
 *
 * <p>这些断言守的是"取值规则只有一处"：标题回落、简介省略、图标相对路径、
 * 作者回落、主标签省略、版本排序、engines 整键省略、来源只由 resolver 填充。
 */
class PluginIndexAssemblerMappingTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-25T10:00:00Z"), ZoneOffset.UTC);
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    private final PluginPublicUrlBuilder urls =
            new PluginPublicUrlBuilder("https://hub.example.com", "/");

    private PluginIndexAssembler assemblerReturning(DistributionSource source) {
        PluginDistributionSourceResolver resolver = (packageName, version, ctx) -> source;
        return new PluginIndexAssembler(resolver, urls, CLOCK);
    }

    private static ProbeContext ctx() {
        return new ProbeContext(Duration.ofSeconds(20), 8, CLOCK);
    }

    private static Plugin listedPlugin(String packageName) {
        Plugin plugin = new Plugin(7L, "demo", packageName, "author-1", PluginVisibility.PUBLIC);
        plugin.pointToLatestVersion(1L);
        return plugin;
    }

    private static PluginVersion listedVersion(String version, long publishTimestamp) {
        PluginVersion entity = new PluginVersion(1L, version, PluginSourceType.GIT,
                PluginSubmitSource.FOLDER, "author-1");
        entity.setGitUrl("https://git.example.com/team/bar.git");
        entity.setGitCommit(COMMIT);
        publish(entity, publishTimestamp);
        return entity;
    }

    private static void publish(PluginVersion version, long timestamp) {
        version.setStatus(PluginVersionStatus.UPLOADED);
        version.markPublished(Instant.ofEpochSecond(timestamp));
    }

    @Test
    @DisplayName("标题：单语展示名同时填 zh/en；展示名为空时 en 回落包名；无简介则整键省略")
    void mapsTitleAndDescriptionWithFallbacks() {
        Plugin plugin = listedPlugin("@team/bar");
        plugin.setDisplayName("条形");
        PluginIndexEntry entry = new PluginIndexEntry(plugin, "team", "团队空间", "作者甲", null, null,
                List.of(PluginIndexVersionRow.of(listedVersion("1.0.0", 1_800_000_000L))));

        DshIndexDocument document = assemblerReturning(
                new DistributionSource.Npm("https://npm.example.com", "bar", "1.0.0"))
                .assemble(new PluginIndexInput(LocalizedText.enOnly("Market"), null, List.of(), List.of(entry)),
                        ctx());

        DshIndexPlugin mapped = document.plugins().get(0);
        assertThat(mapped.name()).isEqualTo("@team/bar");
        assertThat(mapped.title().zh()).isEqualTo("条形");
        assertThat(mapped.title().en()).isEqualTo("条形");
        assertThat(mapped.description()).isNull();
        assertThat(mapped.homepage()).isEqualTo("https://hub.example.com/plugins/team/demo");
        assertThat(mapped.pluginKey()).isEqualTo(PluginMarketContract.pluginKey("@team/bar"));
    }

    @Test
    @DisplayName("展示名缺失时 en 回落包名（索引第 3 条要求 title.en 必填）")
    void fallsBackToPackageNameWhenDisplayNameMissing() {
        Plugin plugin = listedPlugin("@team/bar");
        PluginIndexEntry entry = new PluginIndexEntry(plugin, "team", "团队空间", "作者甲", null, null,
                List.of(PluginIndexVersionRow.of(listedVersion("1.0.0", 1_800_000_000L))));

        DshIndexPlugin mapped = assemblerReturning(
                new DistributionSource.Npm("https://npm.example.com", "bar", "1.0.0"))
                .assemble(new PluginIndexInput(LocalizedText.enOnly("Market"), null, List.of(),
                        List.of(entry)), ctx()).plugins().get(0);

        assertThat(mapped.title().zh()).isNull();
        assertThat(mapped.title().en()).isEqualTo("@team/bar");
    }

    @Test
    @DisplayName("作者优先取归属人展示名，缺失才回落空间名；主标签为空时字段缺省；图标对象键转相对路径")
    void mapsAuthorCategoryAndIcon() {
        Plugin plugin = listedPlugin("bar");
        plugin.setActiveAvatarId("dsh/icons/0123456789abcdef.png");
        PluginIndexEntry entry = new PluginIndexEntry(plugin, "team", "团队空间", null, null,
                plugin.getActiveAvatarId(), List.of(PluginIndexVersionRow.of(listedVersion("1.0.0", 1_800_000_000L))));

        DshIndexDocument document = assemblerReturning(
                new DistributionSource.Npm("https://npm.example.com", "bar", "1.0.0"))
                .assemble(new PluginIndexInput(LocalizedText.enOnly("Market"), null, List.of(),
                        List.of(entry)), ctx());

        DshIndexPlugin mapped = document.plugins().get(0);
        assertThat(mapped.author()).isEqualTo("团队空间");
        assertThat(mapped.icon()).isEqualTo("icons/0123456789abcdef.png");
        assertThat(mapped.category()).isNull();
        assertThat(mapped.versions()).hasSize(1);
        assertThat(mapped.versions().get(0).source().type()).isEqualTo("npm");
    }

    @Test
    @DisplayName("新头像对象键转 ../plugin-avatars/... 相对路径，相对 /dsh/index.json 解析为 /plugin-avatars/...")
    void mapsNewAvatarKeyToParentRelativeIconPath() {
        String key = "plugin-avatars/3/0c981653-eb38-4f21-9a01-000000000001.png";
        assertThat(PluginIndexAssembler.iconRelativePath(key))
                .isEqualTo("../" + key);
        assertThat(PluginIndexAssembler.iconRelativePath("dsh/icons/0123456789abcdef.svg"))
                .isEqualTo("icons/0123456789abcdef.svg");
        assertThatThrownBy(() -> PluginIndexAssembler.iconRelativePath("other/bucket/icon.png"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("主标签取查询侧算好的 slug；仓库地址来自版本（插件行不再存）")
    void keepsPrimaryCategoryAndRepository() {
        Plugin plugin = listedPlugin("bar");
        PluginIndexEntry entry = new PluginIndexEntry(plugin, "team", "团队", "作者甲", "devtools", null,
                List.of(PluginIndexVersionRow.of(listedVersion("1.0.0", 1_800_000_000L))));

        DshIndexPlugin mapped = assemblerReturning(
                new DistributionSource.Npm("https://npm.example.com", "bar", "1.0.0"))
                .assemble(new PluginIndexInput(LocalizedText.enOnly("Market"), null, List.of(),
                        List.of(entry)), ctx()).plugins().get(0);

        assertThat(mapped.category()).isEqualTo("devtools");
        assertThat(mapped.author()).isEqualTo("作者甲");
        assertThat(mapped.repositoryUrl()).isEqualTo("https://git.example.com/team/bar.git");
    }

    @Test
    @DisplayName("版本按上架时间倒序；engines 为空时整键省略")
    void sortsVersionsByPublishTimestampDescending() {
        Plugin plugin = listedPlugin("bar");
        PluginVersion older = listedVersion("1.0.0", 1_700_000_000L);
        PluginVersion newer = listedVersion("1.1.0", 1_800_000_000L);
        newer.setEnginesDsh(">=1.0.0");
        PluginIndexEntry entry = new PluginIndexEntry(plugin, "team", "团队", "作者甲", null, null,
                List.of(PluginIndexVersionRow.of(older), PluginIndexVersionRow.of(newer)));

        DshIndexPlugin mapped = assemblerReturning(
                new DistributionSource.Npm("https://npm.example.com", "bar", "1.0.0"))
                .assemble(new PluginIndexInput(LocalizedText.enOnly("Market"), null, List.of(),
                        List.of(entry)), ctx()).plugins().get(0);

        assertThat(mapped.versions()).extracting(DshIndexVersion::version)
                .containsExactly("1.1.0", "1.0.0");
        assertThat(mapped.versions().get(0).enginesDsh()).isEqualTo(">=1.0.0");
        assertThat(mapped.versions().get(1).enginesDsh()).isNull();
    }

    @Test
    @DisplayName("来源不可判定 → 整份构建失败，绝不写占位来源（§8.4 第 16 条）")
    void failsBuildWhenSourceIsUnavailable() {
        Plugin plugin = listedPlugin("bar");
        PluginIndexEntry entry = new PluginIndexEntry(plugin, "team", "团队", "作者甲", null, null,
                List.of(PluginIndexVersionRow.of(listedVersion("1.0.0", 1_800_000_000L))));

        assertThatThrownBy(() -> assemblerReturning(new DistributionSource.Unavailable("HTTP_502"))
                .assemble(new PluginIndexInput(LocalizedText.enOnly("Market"), null, List.of(),
                        List.of(entry)), ctx()))
                .isInstanceOfSatisfying(DomainInternalException.class, failure ->
                        assertThat(IndexValidationError.violationsOf(failure))
                                .extracting(IndexValidationError::toChinesePhrase)
                                .contains("分发来源无法确定"));
    }

    @Test
    @DisplayName("publishTimestamp 缺失 → 构建失败（不是跳过该版本）")
    void failsBuildWhenPublishTimestampIsMissing() {
        Plugin plugin = listedPlugin("bar");
        PluginVersion version = new PluginVersion(1L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author-1");
        publish(version, 1_800_000_000L);
        // 撤版再上架不会清 publishTimestamp，这里直接构造"PUBLISHED 但时间为空"的缺陷行。
        PluginVersion withoutTimestamp = new PluginVersion(1L, "1.0.1", PluginSourceType.GIT,
                PluginSubmitSource.FOLDER, "author-1");
        PluginIndexEntry entry = new PluginIndexEntry(plugin, "team", "团队", "作者甲", null, null,
                List.of(PluginIndexVersionRow.of(version), PluginIndexVersionRow.of(withoutTimestamp)));

        assertThatThrownBy(() -> assemblerReturning(
                new DistributionSource.Npm("https://npm.example.com", "bar", "1.0.0"))
                .assemble(new PluginIndexInput(LocalizedText.enOnly("Market"), null, List.of(),
                        List.of(entry)), ctx()))
                .isInstanceOfSatisfying(DomainInternalException.class, failure ->
                        assertThat(IndexValidationError.violationsOf(failure))
                                .extracting(IndexValidationError::rule)
                                .contains(IndexValidationError.RULE_PUBLISH_TIMESTAMP));
    }
}
