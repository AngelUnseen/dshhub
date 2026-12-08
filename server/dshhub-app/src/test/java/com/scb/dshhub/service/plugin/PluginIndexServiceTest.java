package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.index.DshIndexCategory;
import com.scb.dshhub.domain.plugin.index.IndexPointer;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.index.PluginIndexAssembler;
import com.scb.dshhub.domain.plugin.index.PluginIndexEntry;
import com.scb.dshhub.domain.plugin.index.PluginIndexPublisherPort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.dto.SitePresentationResponse;
import com.scb.dshhub.dto.SitePresentationSection;
import com.scb.dshhub.dto.SitePresentationSettings;
import com.scb.dshhub.repository.PluginIndexQueryRepository;
import com.scb.dshhub.service.SitePresentationService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 索引读路径与状态门面（design §4.4）。
 *
 * <p>核心断言只有一条：<b>{@code currentIndex()} 不查库</b>。登录态或审核故障不许把
 * {@code /dsh/index.json} 变成 5xx，所以读路径只碰"指针 + 进程内缓存"两样东西。
 */
class PluginIndexServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private PluginIndexQueryRepository queryRepository;
    private PluginIndexPublisherPort publisher;
    private PluginIndexStateRepository stateRepository;
    private PluginIndexReadCache readCache;
    private PluginIndexService service;

    @BeforeEach
    void setUp() {
        queryRepository = mock(PluginIndexQueryRepository.class);
        publisher = mock(PluginIndexPublisherPort.class);
        stateRepository = mock(PluginIndexStateRepository.class);
        readCache = new PluginIndexReadCache(Clock.fixed(NOW, ZoneOffset.UTC), 60L);
        service = service(true);
    }

    @Test
    @DisplayName("市场关闭 → 读路径直接返回空，且不读指针")
    void currentIndexIsEmptyWhenTheMarketIsDisabled() {
        PluginIndexService disabled = service(false);

        assertThat(disabled.currentIndex()).isEmpty();
        verify(publisher, never()).readPointer();
    }

    @Test
    @DisplayName("指针未生成 → 空（上层 404，不是 5xx）")
    void currentIndexIsEmptyWithoutAPointer() {
        when(publisher.readPointer()).thenReturn(Optional.empty());

        assertThat(service.currentIndex()).isEmpty();
        verify(publisher, never()).readVersioned(anyString());
    }

    @Test
    @DisplayName("有指针 → 返回指针世代的正文，ETag 为 dsh-gen-{gen}")
    void currentIndexReadsThePointedGeneration() {
        byte[] body = "{\"format\":1,\"plugins\":[]}".getBytes(StandardCharsets.UTF_8);
        when(publisher.readPointer()).thenReturn(Optional.of(pointer(3L, "dsh/index/v0000000003.json")));
        when(publisher.readVersioned("dsh/index/v0000000003.json")).thenReturn(body);

        PluginIndexReadCache.Snapshot snapshot = service.currentIndex().orElseThrow();

        assertThat(snapshot.bytes()).isEqualTo(body);
        assertThat(snapshot.gen()).isEqualTo(3L);
        assertThat(snapshot.etag()).isEqualTo(PluginMarketContract.deriveEtag(3L));
        assertThat(snapshot.etag()).isEqualTo("\"dsh-gen-3\"");
    }

    @Test
    @DisplayName("同一世代重复读取只搬一次对象存储（缓存按 gen 命中）")
    void currentIndexServesRepeatedReadsFromTheCache() {
        byte[] body = "{\"format\":1}".getBytes(StandardCharsets.UTF_8);
        when(publisher.readPointer()).thenReturn(Optional.of(pointer(4L, "dsh/index/v0000000004.json")));
        when(publisher.readVersioned(anyString())).thenReturn(body);

        service.currentIndex().orElseThrow();
        service.currentIndex().orElseThrow();

        verify(publisher, times(1)).readVersioned(anyString());
    }

    @Test
    @DisplayName("currentEtag 由指针 gen 派生；无指针为空")
    void currentEtagComesFromThePointerGeneration() {
        when(publisher.readPointer()).thenReturn(Optional.of(pointer(9L, "dsh/index/v0000000009.json")));
        assertThat(service.currentEtag()).contains("\"dsh-gen-9\"");

        when(publisher.readPointer()).thenReturn(Optional.empty());
        assertThat(service.currentEtag()).isEmpty();
    }

    @Test
    @DisplayName("markDirty 只置脏并落库一次")
    void markDirtyFlagsTheSingleStateRow() {
        PluginIndexState state = PluginIndexState.seeded();
        when(stateRepository.lockById((short) 1)).thenReturn(Optional.of(state));
        ReflectionTestUtils.setField(state, "dirty", false);

        service.rebuild();

        assertThat(state.isDirty()).isTrue();
        verify(stateRepository, times(1)).save(state);
    }

    @Test
    @DisplayName("state() 投影出 dirty / gen / lastBuiltAt；无状态行时回落 0")
    void stateProjectsTheRuntimeRow() {
        PluginIndexState state = PluginIndexState.seeded();
        state.claim(5L, NOW.plusSeconds(120), "owner");
        state.markBuilt(5L, NOW, "dsh/index/v0000000005.json", "\"dsh-gen-5\"", 42L, NOW, null);
        when(stateRepository.findById((short) 1)).thenReturn(Optional.of(state));
        service.recordBuiltCount(7);

        PluginIndexService.IndexStateView view = service.state();

        assertThat(view.dirty()).isFalse();
        assertThat(view.gen()).isEqualTo(5L);
        assertThat(view.lastBuiltAt()).isEqualTo(NOW);
        assertThat(view.pluginCount()).isEqualTo(7);

        when(stateRepository.findById((short) 1)).thenReturn(Optional.empty());
        PluginIndexService.IndexStateView empty = service.state();
        assertThat(empty.gen()).isZero();
        assertThat(empty.lastBuiltAt()).isNull();
    }

    @Test
    @DisplayName("loadInput：站点名进四语言标题，标签取词表，插件数与超限标记透出")
    void loadInputAssemblesTitleCategoriesAndRows() {
        when(queryRepository.loadVisibleCategories()).thenReturn(List.of(
                new DshIndexCategory("dev-tools", LocalizedText.of("开发工具", "Dev Tools", null, null))));
        PluginIndexQueryRepository.IndexRows rows =
                new PluginIndexQueryRepository.IndexRows(List.of(sampleEntry()), true);
        when(queryRepository.loadIndexablePlugins(PluginMarketContract.INDEX_MAX_PLUGINS)).thenReturn(rows);

        PluginIndexService.PreparedInput prepared = service.loadInput();

        LocalizedText title = prepared.input().title();
        assertThat(title.zh()).isEqualTo("Acme 插件市场");
        assertThat(title.en()).isEqualTo("Acme Plugin Market");
        assertThat(title.ko()).isEqualTo("Acme 플러그인 마켓");
        assertThat(title.ru()).isEqualTo("Acme Маркетплейс плагинов");
        assertThat(prepared.input().categories()).hasSize(1);
        assertThat(prepared.pluginCount()).isEqualTo(1);
        assertThat(prepared.overflow()).isTrue();
    }

    @Test
    @DisplayName("裁决 D6：上传型来源开关在没有自检 bean 时返回 true（已登记偏离）")
    void uploadSourcesAreDisabledWithoutARegistryWriter() {
        assertThat(service.uploadSourcesEnabled()).isFalse();
    }

    @Test
    @DisplayName("裁决 D5：候选项上限是常量 500，不接受配置调大")
    void maxPluginsIsTheFrozenConstant() {
        assertThat(service.maxPlugins()).isEqualTo(PluginMarketContract.INDEX_MAX_PLUGINS);
        assertThat(PluginMarketContract.INDEX_MAX_PLUGINS).isEqualTo(500);
    }

    @Test
    @DisplayName("maxBytes 非正时回落到契约常量")
    void maxBytesFallsBackToTheContractConstant() {
        PluginIndexService fallback = new PluginIndexService(queryRepository, assembler(), publisher,
                stateRepository, readCache, sitePresentation(), new PluginPublicUrlBuilder("https://dshhub.example.com", "/"),
                Clock.fixed(NOW, ZoneOffset.UTC), mock(com.scb.dshhub.domain.plugin.source.NpmRegistryPort.class), true, 0L,
                PluginMarketContract.INDEX_CACHE_MAX_AGE_SECONDS);

        assertThat(fallback.maxBytes()).isEqualTo(PluginMarketContract.INDEX_MAX_BYTES);
    }

    @Test
    @DisplayName("index-max-age 可配置：默认 60，配置 300 时头部同步变化（有效期与生效时间同源）")
    void indexCacheControlFollowsTheConfiguredMaxAge() {
        assertThat(service.indexCacheControl()).isEqualTo("public, max-age=60");

        PluginIndexService longer = new PluginIndexService(queryRepository, assembler(), publisher,
                stateRepository, readCache, sitePresentation(),
                new PluginPublicUrlBuilder("https://dshhub.example.com", "/"),
                Clock.fixed(NOW, ZoneOffset.UTC),
                mock(com.scb.dshhub.domain.plugin.source.NpmRegistryPort.class), true,
                PluginMarketContract.INDEX_MAX_BYTES, 300);

        assertThat(longer.indexCacheControl()).isEqualTo("public, max-age=300");
        // 非正值回落到契约默认值，不允许出现 max-age=0 或负数。
        PluginIndexService invalid = new PluginIndexService(queryRepository, assembler(), publisher,
                stateRepository, readCache, sitePresentation(),
                new PluginPublicUrlBuilder("https://dshhub.example.com", "/"),
                Clock.fixed(NOW, ZoneOffset.UTC),
                mock(com.scb.dshhub.domain.plugin.source.NpmRegistryPort.class), true,
                PluginMarketContract.INDEX_MAX_BYTES, -1);
        assertThat(invalid.indexCacheControl()).isEqualTo("public, max-age=60");
    }

    @Test
    @DisplayName("recordBuiltCount 不吃负数（统计位不能变成 -1）")
    void recordBuiltCountClampsNegativeValues() {
        service.recordBuiltCount(-5);

        assertThat(service.lastPluginCount()).isZero();
    }

    @Test
    @DisplayName("urls() 暴露的构建器与 /dsh/* 实际路由同源")
    void urlsPointToTheDshPaths() {
        assertThat(service.urls().indexUrl()).isEqualTo("https://dshhub.example.com/dsh/index.json");
        assertThat(service.urls().installIndexDocUrl())
                .isEqualTo("https://dshhub.example.com/dsh/install/index.md");
    }

    // ---------------------------------------------------------------- fixtures

    private PluginIndexService service(boolean marketEnabled) {
        return new PluginIndexService(queryRepository, assembler(), publisher, stateRepository, readCache,
                sitePresentation(), new PluginPublicUrlBuilder("https://dshhub.example.com", "/"),
                Clock.fixed(NOW, ZoneOffset.UTC), mock(com.scb.dshhub.domain.plugin.source.NpmRegistryPort.class), marketEnabled, PluginMarketContract.INDEX_MAX_BYTES,
                PluginMarketContract.INDEX_CACHE_MAX_AGE_SECONDS);
    }

    private PluginIndexAssembler assembler() {
        return new PluginIndexAssembler(mock(com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver.class),
                new PluginPublicUrlBuilder("https://dshhub.example.com", "/"),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static SitePresentationService sitePresentation() {
        SitePresentationService presentation = mock(SitePresentationService.class);
        SitePresentationSettings settings = new SitePresentationSettings("Acme", null, null,
                Map.of("hero", SitePresentationSection.defaults()), Map.of());
        when(presentation.current()).thenReturn(new SitePresentationResponse(settings, 1L));
        return presentation;
    }

    private static IndexPointer pointer(long gen, String key) {
        return new IndexPointer(PluginMarketContract.PLUGIN_INDEX_FORMAT, gen, key, "sha", 12L, NOW, null);
    }

    /** 一个最小的索引条目（{@code loadInput} 只做透传，不读条目内部字段）。 */
    private static PluginIndexEntry sampleEntry() {
        Plugin plugin = new Plugin(1L, "hello", "dsh-plugin-hello", "author-1", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 10L);
        plugin.pointToLatestVersion(20L);
        return new PluginIndexEntry(plugin, "team-a", "Team A", "Alice", null, null, List.of());
    }
}
