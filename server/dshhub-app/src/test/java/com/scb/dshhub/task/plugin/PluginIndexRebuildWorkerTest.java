package com.scb.dshhub.task.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.plugin.source.DistributionSource;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver;
import com.scb.dshhub.domain.plugin.index.DshIndexCategory;
import com.scb.dshhub.domain.plugin.index.IndexPointer;
import com.scb.dshhub.domain.plugin.index.PluginIndexAssembler;
import com.scb.dshhub.domain.plugin.index.PluginIndexEntry;
import com.scb.dshhub.domain.plugin.index.PluginIndexInput;
import com.scb.dshhub.domain.plugin.index.PluginIndexPublisherPort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.index.PluginIndexVersionRow;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.index.PublishedIndexRef;
import com.scb.dshhub.service.plugin.PluginIndexReadCache;
import com.scb.dshhub.service.plugin.PluginIndexService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

/**
 * 索引重建 worker 的一轮循环（design §4.3，裁决 D2 / D5 / D10 / D12）。
 *
 * <p>四条断言对应四件"出错就无法回滚"的事：
 * <ul>
 *   <li>认领必须在<b>行锁 + 短事务</b>内推进 {@code gen} 并写租约（多副本同一代只有一个构建者）；</li>
 *   <li>构建期间<b>不持有事务</b>，成功率与探测时长无关；</li>
 *   <li>失败<b>不推进指针</b>，保留上一版继续服务，{@code dirty} 保持 true；</li>
 *   <li>失败<b>不产生 {@code PLUGIN_*} 错误码</b>，只写 {@code V{n}: 中文短语}（D10）。</li>
 * </ul>
 *
 * <p>刻意用<b>真实</b>的 {@link PluginIndexAssembler}（它是 final 的纯函数，本就不该被 mock）：
 * 这样失败路径走的是真实的 18 条校验，而不是"让 mock 抛一个异常"。
 */
class PluginIndexRebuildWorkerTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");
    private static final Instant FAR_FUTURE = Instant.parse("2030-01-01T00:00:00Z");
    private static final String REGISTRY = "https://registry.npmjs.org";

    private PluginIndexService indexService;
    private PluginDistributionSourceResolver resolver;
    private PluginIndexStateRepository stateRepository;
    private PluginIndexPublisherPort publisher;
    private PluginIndexReadCache readCache;
    private AuditLogService auditLogService;
    private SimpleMeterRegistry meterRegistry;
    private PluginIndexState state;
    private PluginIndexRebuildWorker worker;

    @BeforeEach
    void setUp() {
        indexService = mock(PluginIndexService.class);
        resolver = mock(PluginDistributionSourceResolver.class);
        stateRepository = mock(PluginIndexStateRepository.class);
        publisher = mock(PluginIndexPublisherPort.class);
        readCache = new PluginIndexReadCache(Clock.fixed(NOW, ZoneOffset.UTC), 60L);
        auditLogService = mock(AuditLogService.class);
        meterRegistry = new SimpleMeterRegistry();

        state = PluginIndexState.seeded();
        ReflectionTestUtils.setField(state, "dirty", true);
        when(stateRepository.lockById((short) 1)).thenReturn(Optional.of(state));
        when(stateRepository.findById((short) 1)).thenReturn(Optional.of(state));

        PluginIndexAssembler assembler = new PluginIndexAssembler(resolver,
                new PluginPublicUrlBuilder("https://dshhub.example.com", "/"),
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(indexService.loadInput()).thenReturn(preparedInput(1, false));
        when(indexService.assembler()).thenReturn(assembler);
        when(indexService.maxPlugins()).thenReturn(PluginMarketContract.INDEX_MAX_PLUGINS);
        when(indexService.maxBytes()).thenReturn(PluginMarketContract.INDEX_MAX_BYTES);
        when(indexService.readCache()).thenReturn(readCache);
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Npm(REGISTRY, "dsh-plugin-hello", "1.0.0"));
        when(publisher.publishVersioned(any(), anyLong())).thenAnswer(invocation -> {
            byte[] body = invocation.getArgument(0);
            long gen = invocation.getArgument(1);
            byte[] safe = body == null ? new byte[0] : body;
            return new PublishedIndexRef(PluginMarketContract.indexObjectKey(gen), "sha-" + gen, safe.length, gen);
        });

        worker = newWorker(Duration.ofMinutes(2));
    }

    @Test
    @DisplayName("不脏就不认领：连输入都不加载")
    void doesNothingWhenTheStateIsClean() {
        ReflectionTestUtils.setField(state, "dirty", false);

        worker.runOnce();

        verify(publisher, never()).publishVersioned(any(), anyLong());
        verify(indexService, never()).loadInput();
    }

    @Test
    @DisplayName("别的副本仍持租约时跳过（不并发构建同一代）")
    void skipsWhileAnotherReplicaHoldsTheLease() {
        state.claim(1L, NOW.plusSeconds(30), "other-replica");

        worker.runOnce();

        verify(publisher, never()).publishVersioned(any(), anyLong());
        assertThat(state.getLeaseOwner()).isEqualTo("other-replica");
    }

    @Test
    @DisplayName("认领推进 gen 并写租约；构建成功后切指针、落 builtGen、释放租约")
    void publishesAndCompletesTheClaim() {
        worker.runOnce();

        ArgumentCaptor<PublishedIndexRef> ref = ArgumentCaptor.forClass(PublishedIndexRef.class);
        verify(publisher, times(1)).publishVersioned(any(), anyLong());
        verify(publisher, times(1)).switchPointer(ref.capture());

        assertThat(ref.getValue().key()).isEqualTo("dsh/index/v0000000001.json");
        assertThat(ref.getValue().gen()).isEqualTo(1L);
        assertThat(state.getGen()).isEqualTo(1L);
        assertThat(state.getBuiltGenForRead()).isEqualTo(1L);
        assertThat(state.getCurrentKey()).isEqualTo("dsh/index/v0000000001.json");
        assertThat(state.getCurrentEtag()).isEqualTo("\"dsh-gen-1\"");
        assertThat(state.getCurrentSizeBytes()).isEqualTo(ref.getValue().size());
        assertThat(state.getLastError()).isNull();
        assertThat(state.isDirty()).isFalse();
        assertThat(state.getLeaseUntil()).isNull();
        assertThat(state.getLeaseOwner()).isNull();
        assertThat(readCache.cachedGeneration()).hasValue(1L);
        verify(indexService, times(1)).recordBuiltCount(1);
    }

    @Test
    @DisplayName("存储里的已发布世代领先 DB（数据库被重置过）：认领从它之后开始，不覆盖已占用的版本键")
    void claimStartsAboveThePublishedGeneration() {
        when(publisher.readPointer()).thenReturn(Optional.of(new IndexPointer(1, 7L,
                "dsh/index/v0000000007.json", "sha-of-v7", 10L, NOW.minusSeconds(60), null)));

        worker.runOnce();

        // 用 gen=1 重发会撞上存储里已有的 v0000000001.json，指针的 sha256 / size 随即与正文不符。
        verify(publisher, times(1)).publishVersioned(any(), eq(8L));
        assertThat(state.getGen()).isEqualTo(8L);
        assertThat(state.getBuiltGenForRead()).isEqualTo(8L);
        assertThat(state.getCurrentKey()).isEqualTo("dsh/index/v0000000008.json");
    }

    @Test
    @DisplayName("构建失败：不切指针、保留上一版、dirty 仍为 true、last_error 为 V{n}: 中文短语")
    void keepsThePreviousIndexWhenTheBuildFails() {
        givenAnExistingPublishedIndex();
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Unavailable("NPM_UNREACHABLE"));

        worker.runOnce();

        verify(publisher, never()).switchPointer(any());
        assertThat(state.getCurrentKey()).isEqualTo("dsh/index/v0000000004.json");
        assertThat(state.getBuiltGenForRead()).isEqualTo(4L);
        assertThat(state.isDirty()).isTrue();
        assertThat(state.getLastError()).isEqualTo("V16: 分发来源无法确定");
        assertThat(state.getLeaseUntil()).isNull();
        assertThat(failureCount()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("发布失败（对象存储抖动）：不推进指针，兜底文案用 BUILD_FAILED 前缀而不是 V0")
    void keepsThePreviousIndexWhenPublishingFails() {
        org.mockito.Mockito.doThrow(new IllegalStateException("object storage is unavailable"))
                .when(publisher).publishVersioned(any(), anyLong());

        worker.runOnce();

        verify(publisher, never()).switchPointer(any());
        assertThat(state.isDirty()).isTrue();
        // V1–V18 是 18 条强校验的稳定契约，未预期异常不能占用 V 码位。
        assertThat(state.getLastError()).isEqualTo("BUILD_FAILED: IllegalStateException");
        assertThat(state.getLastError()).doesNotStartWith("V");
        assertThat(failureCount()).isEqualTo(1.0);
        assertThat(state.getLeaseUntil()).isNull();
    }

    @Test
    @DisplayName("失败时不产生 PLUGIN_* 错误码（D10：那是用户可见契约）")
    void buildFailuresNeverSurfaceUserVisibleErrorCodes() {
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Unavailable("BUDGET_EXHAUSTED"));

        worker.runOnce();

        assertThat(state.getLastError()).startsWith("V16: ");
        assertThat(state.getLastError()).doesNotContain("PLUGIN_");
        // 审计动作名是运维口径，不是 API 错误码。
        verify(auditLogService, times(1)).record(anyString(), anyString(), anyString(), anyLong(),
                any(), any(), any(), anyString());
    }

    @Test
    @DisplayName("构建期间又被标脏 → 同一轮再跑一次（不等下一个 tick），最多两轮")
    void runsAgainInTheSameTickWhenMarkedDirtyDuringTheBuild() {
        when(resolver.resolve(anyString(), any(), any())).thenAnswer(invocation -> {
            state.markDirty(FAR_FUTURE);
            return new DistributionSource.Npm(REGISTRY, "dsh-plugin-hello", "1.0.0");
        });

        worker.runOnce();

        verify(publisher, times(2)).publishVersioned(any(), anyLong());
        assertThat(state.getGen()).isEqualTo(2L);
        assertThat(state.getBuiltGenForRead()).isEqualTo(2L);
    }

    @Test
    @DisplayName("候选项超限只记 warn，不失败（D5：上限是常量）")
    void overflowIsWarnedButNeverFailsTheBuild() {
        when(indexService.loadInput())
                .thenReturn(preparedInput(PluginMarketContract.INDEX_MAX_PLUGINS + 1, true));

        worker.runOnce();

        assertThat(state.getLastError()).isNull();
        assertThat(failureCount()).isZero();
        assertThat(state.getBuiltGenForRead()).isEqualTo(1L);
    }

    @Test
    @DisplayName("调度指标按 D12 冻结名为 duration timer / failure counter / count gauge")
    void registersTheFrozenMetricNames() {
        worker.runOnce();

        assertThat(meterRegistry.get("plugin.index.build.duration").timer()).isNotNull();
        assertThat(meterRegistry.get("plugin.index.build.duration").timer().count()).isEqualTo(1L);
        assertThat(meterRegistry.get("plugin.index.build.failure").tag("reason", "build").counter().count())
                .isZero();
        assertThat(meterRegistry.get("plugin.index.plugin.count").gauge()).isNotNull();
    }

    @Test
    @DisplayName("状态行缺失时静默跳过（不抛异常，避免调度池停摆）")
    void doesNothingWhenTheStateRowIsMissing() {
        when(stateRepository.lockById((short) 1)).thenReturn(Optional.empty());

        worker.runOnce();

        verify(indexService, never()).loadInput();
    }

    @Test
    @DisplayName("租约时长为非正数时回落到 120s：认领后仍能完成并释放租约")
    void leaseDurationFallsBackToTwoMinutes() {
        PluginIndexRebuildWorker fallback = newWorker(Duration.ZERO);

        fallback.runOnce();

        assertThat(state.getGen()).isEqualTo(1L);
        assertThat(state.getLeaseUntil()).isNull();
    }

    // ---------------------------------------------------------------- fixtures

    private PluginIndexRebuildWorker newWorker(Duration lease) {
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        return new PluginIndexRebuildWorker(indexService, stateRepository, publisher, auditLogService,
                transactionManager, meterRegistry, Clock.fixed(NOW, ZoneOffset.UTC), lease);
    }

    private void givenAnExistingPublishedIndex() {
        state.claim(4L, NOW.plusSeconds(120), "other-replica");
        state.markBuilt(4L, NOW.minusSeconds(60), "dsh/index/v0000000004.json", "\"dsh-gen-4\"", 10L,
                NOW.minusSeconds(60), null);
        state.markDirty(NOW.minusSeconds(1));
        assertThat(state.isDirty()).isTrue();
    }

    private static PluginIndexService.PreparedInput preparedInput(int pluginCount, boolean overflow) {
        Plugin plugin = new Plugin(1L, "hello", "dsh-plugin-hello", "author-1", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 10L);
        plugin.setDisplayName("你好插件");
        plugin.setSummary("一句话简介");
        plugin.pointToLatestVersion(21L);
        PluginVersion version = new PluginVersion(10L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author-1");
        ReflectionTestUtils.setField(version, "id", 21L);
        int scanAttempt = version.beginScan();
        version.attachScanReport(1L, com.scb.dshhub.domain.plugin.scan.PluginScanVerdict.CLEAR);
        version.finishScan(scanAttempt, false);
        version.markPublished(Instant.ofEpochSecond(1_700_000_000L));
        PluginIndexEntry entry = new PluginIndexEntry(plugin, "team-a", "Team A", "Alice", "dev-tools", null,
                List.of(PluginIndexVersionRow.of(version)));
        // 主标签必须在词表里声明：官方 parser 对未声明的 category 是整份索引拒绝（V18）。
        PluginIndexInput input = new PluginIndexInput(
                LocalizedText.of("Acme 插件市场", "Acme Plugin Market", null, null),
                null,
                List.of(new DshIndexCategory("dev-tools", LocalizedText.enOnly("Dev tools"))),
                List.of(entry));
        return new PluginIndexService.PreparedInput(input, pluginCount, overflow);
    }

    private double failureCount() {
        return meterRegistry.get("plugin.index.build.failure").tag("reason", "build").counter().count();
    }
}
