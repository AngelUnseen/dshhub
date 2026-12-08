package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.index.DshIndexCategory;
import com.scb.dshhub.domain.plugin.index.IndexPointer;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.index.PluginIndexAssembler;
import com.scb.dshhub.domain.plugin.index.PluginIndexInput;
import com.scb.dshhub.domain.plugin.index.PluginIndexPublisherPort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.repository.PluginIndexQueryRepository;
import com.scb.dshhub.service.SitePresentationService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 索引的读路径与状态门面（design §4.3 / §4.4）。
 *
 * <p>职责边界刻意分成两半：
 * <ul>
 *   <li><b>读路径</b>（{@link #currentIndex()}）：只读指针 + 内存缓存，<b>不查库</b>——
 *       登录态或审核故障不许把 {@code /dsh/index.json} 变成 5xx（design §4.4 最后一行）；</li>
 *   <li><b>写路径</b>：{@link #rebuild()} 与 {@link #loadInput()}，只被 worker 与治理动作调用。</li>
 * </ul>
 */
@Service
public class PluginIndexService {

    private static final Logger log = LoggerFactory.getLogger(PluginIndexService.class);

    private static final short STATE_ID = 1;

    /**
     * 索引运行时状态的只读投影。
     *
     * @param dirty 是否仍有未生效的标脏
     * @param gen 当前认领到的世代号
     * @param lastBuiltAt 最近一次构建成功时间
     * @param pluginCount 最近一次成功构建收录的插件数
     */
    public record IndexStateView(boolean dirty, long gen, Instant lastBuiltAt, int pluginCount) {
    }

    private final PluginIndexQueryRepository queryRepository;
    private final PluginIndexAssembler assembler;
    private final PluginIndexPublisherPort publisher;
    private final PluginIndexStateRepository stateRepository;
    private final PluginIndexReadCache readCache;
    private final SitePresentationService sitePresentation;
    private final PluginPublicUrlBuilder urls;
    private final Clock clock;
    private final boolean marketEnabled;
    private final NpmRegistryPort npmRegistry;
    private final int maxPlugins;
    private final long maxBytes;
    private final int indexMaxAgeSeconds;

    /** 最近一次成功构建的插件数（库里没有该列，也不需要——它只是市场页的一个统计位）。 */
    private final AtomicReference<Integer> lastPluginCount = new AtomicReference<>(0);

    public PluginIndexService(PluginIndexQueryRepository queryRepository,
                              PluginIndexAssembler assembler,
                              PluginIndexPublisherPort publisher,
                              PluginIndexStateRepository stateRepository,
                              PluginIndexReadCache readCache,
                              SitePresentationService sitePresentation,
                              PluginPublicUrlBuilder urls,
                              Clock clock,
                              NpmRegistryPort npmRegistry,
                              @Value("${dshhub.plugin.market.enabled:true}") boolean marketEnabled,
                              @Value("${dshhub.plugin.index.max-bytes:33554432}") long maxBytes,
                              @Value("${dshhub.plugin.market.index-max-age:60}") int indexMaxAgeSeconds) {
        this.queryRepository = queryRepository;
        this.assembler = assembler;
        this.publisher = publisher;
        this.stateRepository = stateRepository;
        this.readCache = readCache;
        this.sitePresentation = sitePresentation;
        this.urls = urls;
        this.clock = clock;
        this.marketEnabled = marketEnabled;
        this.npmRegistry = npmRegistry;
        // 裁决 D5：候选项上限是常量，不新增配置键——调大它只会把 2 分钟的发布时延承诺一起调没。
        this.maxPlugins = PluginMarketContract.INDEX_MAX_PLUGINS;
        this.maxBytes = maxBytes <= 0 ? PluginMarketContract.INDEX_MAX_BYTES : maxBytes;
        this.indexMaxAgeSeconds = indexMaxAgeSeconds <= 0
                ? PluginMarketContract.INDEX_CACHE_MAX_AGE_SECONDS : indexMaxAgeSeconds;
    }

    /**
     * {@code /dsh/index.json} 的 {@code Cache-Control}（design §7.1、§8.3）。
     *
     * <p>默认 {@code max-age=60}，与「发布后 ≤60s + ε 生效」的时延预算一致。之所以做成配置项：
     * 源站压力大的部署可以调到 300（官方 {@code cdn.dsh.so} 就是 300），代价是生效时间同步变长——
     * 这是策略选择，不该需要改代码重走评审。
     *
     * <p>304 响应必须回带同一个头部（RFC 9110 §15.4.5），否则中间缓存会用错 TTL。
     */
    public String indexCacheControl() {
        return PluginMarketContract.indexCacheControl(indexMaxAgeSeconds);
    }

    public boolean uploadSourcesEnabled() {
        return npmRegistry.supportsPublication();
    }

    /** 市场开关：关闭时 {@code /dsh/index.json} 返回 503（market 关闭），绝不重定向。 */
    public boolean marketEnabled() {
        return marketEnabled;
    }

    public int maxPlugins() {
        return maxPlugins;
    }

    public long maxBytes() {
        return maxBytes;
    }

    public PluginIndexAssembler assembler() {
        return assembler;
    }

    public PluginPublicUrlBuilder urls() {
        return urls;
    }

    public PluginIndexReadCache readCache() {
        return readCache;
    }

    /**
     * 当前索引正文（读路径）。
     *
     * @return 指针未生成 / 市场关闭时为空，调用方按 404 / 503 处理
     */
    public Optional<PluginIndexReadCache.Snapshot> currentIndex() {
        if (!marketEnabled) {
            return Optional.empty();
        }
        Optional<IndexPointer> pointer = publisher.readPointer();
        if (pointer.isEmpty()) {
            return Optional.empty();
        }
        IndexPointer resolved = pointer.get();
        return Optional.of(readCache.get(resolved.gen(), () -> publisher.readVersioned(resolved.key())));
    }

    /** 当前指针的 ETag（{@code If-None-Match} 比对用）。 */
    public Optional<String> currentEtag() {
        return publisher.readPointer().map(pointer -> PluginMarketContract.deriveEtag(pointer.gen()));
    }

    /**
     * 标记索引需要重建。幂等：多次动作只产出 1 份索引（gen 自增合并抖动）。
     *
     * <p>本方法必须留在调用方的事务里（要抢 {@code plugin_index_state} 的行锁并随本次提交落库）。
     * 需要"提交后再标脏"的场景——例如标签挂摘，业务提交成功才算数——由
     * {@link PluginIndexSyncService} 在 {@code afterCommit} 里异步调用本方法。
     */
    @Transactional
    public void rebuild() {
        stateRepository.lockById(STATE_ID).ifPresent(state -> {
            state.markDirty(Instant.now(clock));
            stateRepository.save(state);
        });
    }

    /**
     * 装配索引输入：站点文案 + 可见标签 + 已过滤的插件。
     *
     * <p>三处都来自各自唯一来源：站点名取 {@code SitePresentationService}，标签取词表，
     * 插件取 {@link PluginIndexQueryRepository}（可见性已在那里判过）。
     */
    @Transactional(readOnly = true)
    public PreparedInput loadInput() {
        String siteName = siteName();
        List<DshIndexCategory> categories = queryRepository.loadVisibleCategories();
        PluginIndexQueryRepository.IndexRows rows = queryRepository.loadIndexablePlugins(maxPlugins);
        PluginIndexInput input = new PluginIndexInput(titleOf(siteName), null, categories, rows.entries());
        return new PreparedInput(input, rows.entries().size(), rows.overflow());
    }

    /**
     * 一次构建的输入 + 规模信息。
     *
     * @param input 装配输入
     * @param pluginCount 收录插件数
     * @param overflow 是否超过上限（超过时 worker 只记 warn，不失败——裁决 D5）
     */
    public record PreparedInput(PluginIndexInput input, int pluginCount, boolean overflow) {
    }

    /** 索引运行时状态（市场页「索引状态」段）。 */
    @Transactional(readOnly = true)
    public IndexStateView state() {
        return stateRepository.findById(STATE_ID)
                .map(state -> new IndexStateView(state.isDirty(), state.getGen(), state.getLastBuiltAt(),
                        lastPluginCount.get()))
                .orElseGet(() -> new IndexStateView(false, 0L, null, lastPluginCount.get()));
    }

    /** 构建成功后记录插件数（供市场页展示；不落库，避免为统计新增列）。 */
    public void recordBuiltCount(int pluginCount) {
        lastPluginCount.set(Math.max(pluginCount, 0));
    }

    public int lastPluginCount() {
        return lastPluginCount.get();
    }

    /** 读取单行状态（worker 认领用）。 */
    @Transactional(readOnly = true)
    public Optional<PluginIndexState> findState() {
        return stateRepository.findById(STATE_ID);
    }

    /** 站点名：{@code SitePresentationService} 为空时回落 {@code DSHHub}（design §8.1 title 行）。 */
    private String siteName() {
        String configured = sitePresentation.current().settings().siteName();
        return configured == null || configured.isBlank() ? "DSHHub" : configured.trim();
    }

    /** 四语言标题；{@code ko} / {@code ru} 不是译文而是产品给定的固定文案（§8.1）。 */
    private LocalizedText titleOf(String siteName) {
        return LocalizedText.of(
                siteName + " 插件市场",
                siteName + " Plugin Market",
                siteName + " 플러그인 마켓",
                siteName + " Маркетплейс плагинов");
    }

    /** 便于诊断：当前缓存世代（不含内容）。 */
    public void logCacheState() {
        log.debug("Plugin index read cache generation: {}", readCache.cachedGeneration());
    }
}
