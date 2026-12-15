package com.scb.dshhub.task.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.scb.dshhub.config.PluginIndexSchedulingConfig;
import com.scb.dshhub.domain.plugin.index.IndexValidationError;
import com.scb.dshhub.domain.plugin.index.PluginIndexAssembler;
import com.scb.dshhub.infra.plugin.index.PluginIndexFilePointer;
import com.scb.dshhub.infra.plugin.index.PluginIndexFileRef;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.source.ProbeContext;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.infra.plugin.index.PluginIndexFileService;
import com.scb.dshhub.service.plugin.PluginIndexService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 插件索引文件重建定时任务
 *
 * <p>一轮循环是"认领 → 查询 → 汇编 → 校验 → 发布 → 切指针 → 收尾"：
 * <ol>
 *   <li>认领在<b>行锁 + 短事务</b>内完成（{@code SELECT FOR UPDATE} → {@code gen+1} → 写租约），
 *       多副本下同一代只有一个构建者；</li>
 *   <li>构建期间<b>不持有事务</b>：探测要 20s 预算，长事务会把连接池与行锁一起拖死；</li>
 *   <li>失败<b>不推进指针</b>：保留上一版索引继续服务（{@code PRD §8.6}），
 *       {@code dirty} 保持 true，{@code last_error} 写 {@code V{n}: 中文短语}；</li>
 *   <li>构建成功但期间又被标脏 → <b>同一轮再跑一次</b>，不等下一个 tick。</li>
 * </ol>
 *
 * <p>刻意<b>不产生 {@code PLUGIN_*} 错误码</b>（裁决 D10）：那是用户可见契约，
 * {@code LocalizedDomainException} 会拒绝未冻结的码；索引构建失败是后台事件，只进日志、指标与审计。
 */
@Component
public class PluginIndexFileRebuildTask {

    private static final Logger log = LoggerFactory.getLogger(PluginIndexFileRebuildTask.class);

    private static final short STATE_ID = 1;

    /** 同一轮最多连跑几次（构建期间反复标脏时避免无限循环）。 */
    private static final int MAX_ROUNDS_PER_TICK = 2;

    private final PluginIndexService pluginIndexService;
    private final PluginIndexStateRepository pluginIndexStateRepository;
    private final PluginIndexFileService pluginIndexFileService;
    private final AuditLogService auditLogService;
    private final TransactionTemplate transactionTemplate;
    private final MeterRegistry meterRegistry;
    private final Timer buildTimer;
    private final Counter buildFailureCounter;
    private final Clock clock;
    private final long leaseSeconds;
    private final String owner;

    public PluginIndexFileRebuildTask(PluginIndexService pluginIndexService,
                                      PluginIndexStateRepository pluginIndexStateRepository,
                                      PluginIndexFileService pluginIndexFileService,
                                      AuditLogService auditLogService,
                                      PlatformTransactionManager transactionManager,
                                      MeterRegistry meterRegistry,
                                      Clock clock,
                                      @Value("${dshhub.plugin.index.lease:PT2M}") java.time.Duration lease) {
        this.pluginIndexService = pluginIndexService;
        this.pluginIndexStateRepository = pluginIndexStateRepository;
        this.pluginIndexFileService = pluginIndexFileService;
        this.auditLogService = auditLogService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.meterRegistry = meterRegistry;
        this.clock = clock;
        this.leaseSeconds = lease == null || lease.isNegative() || lease.isZero() ? 120L : lease.toSeconds();
        this.owner = hostName() + "-" + UUID.randomUUID().toString().substring(0, 8);
        this.buildTimer = Timer.builder("plugin.index.build.duration")
                .description("Structured plugin index build duration")
                .register(meterRegistry);
        this.buildFailureCounter = Counter.builder("plugin.index.build.failure")
                .description("Number of failed structured plugin index builds")
                .tag("reason", "build")
                .register(meterRegistry);
        Gauge.builder("plugin.index.plugin.count", pluginIndexService,
                        PluginIndexService::lastPluginCount)
                .description("Number of plugins included in the last successful index build")
                .register(meterRegistry);
    }

    /**
     * 调度入口。{@code fixedDelay} 而不是 {@code fixedRate}：上一轮跑多久都不叠加，
     * 慢构建不会堆积成并发构建。
     */
    @Scheduled(
            fixedDelayString = "${dshhub.plugin.index.interval-ms:10000}",
            initialDelayString = "${dshhub.plugin.index.initial-delay-ms:15000}",
            scheduler = PluginIndexSchedulingConfig.SCHEDULER_BEAN_NAME)
    public void rebuild() {
        try {
            for (int round = 0; round < MAX_ROUNDS_PER_TICK; round++) {
                Optional<Claim> claim = claim();
                if (claim.isEmpty()) {
                    return;
                }
                boolean againNeeded = buildOnce(claim.get());
                if (!againNeeded) {
                    return;
                }
            }
        } catch (RuntimeException e) {
            // 调度线程里绝不抛：一个未捕获异常会让整个调度池停止后续触发。
            buildFailureCounter.increment();
            log.warn("Plugin index worker tick failed: {}", e.getClass().getSimpleName(), e);
        }
    }

    /**
     * 一次占用 → 构建 → 收尾。
     *
     * @return {@code true} 表示"构建期间又被标脏"，调用方应在同一轮再跑一次
     */
    private boolean buildOnce(Claim claim) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            PluginIndexService.PreparedInput prepared = pluginIndexService.loadInput();
            if (prepared.overflow()) {
                // 裁决 D5：上限是常量，超限只 warn，不新增配置键、也不让构建失败。
                log.warn("Plugin index candidate count exceeded the limit of {}; the index is truncated",
                        pluginIndexService.maxPlugins());
            }
            ProbeContext probeContext = new ProbeContext(PluginMarketContract.INDEX_PROBE_BUDGET,
                    PluginMarketContract.INDEX_PROBE_CONCURRENCY, clock);
            PluginIndexAssembler assembler = pluginIndexService.assembler();
            byte[] json = assembler.build(prepared.input(), probeContext, pluginIndexService.maxBytes());
            PluginIndexFileRef ref = pluginIndexFileService.writePluginIndexFile(json, claim.gen());
            complete(claim, ref);
            pluginIndexService.readCache().put(json, claim.gen());
            pluginIndexService.recordBuiltCount(prepared.pluginCount());
            log.info("Plugin index generation {} published: {} plugins, {} bytes",
                    claim.gen(), prepared.pluginCount(), json.length);
            return isDirtyNow();
        } catch (LocalizedDomainException e) {
            // 构建失败的校验清单由 IndexValidationError#buildFailure 放进 details；
            // 这里只取第一条写 last_error，其余细节留在异常里随日志上报。
            failBuild(claim, IndexValidationError.violationsOf(e).stream().findFirst().orElse(null), e);
            return false;
        } catch (RuntimeException e) {
            // 发布失败（对象存储抖动）同样不推进指针、保留上一版。
            log.warn("Plugin index generation {} could not be published: {}", claim.gen(),
                    e.getClass().getSimpleName(), e);
            failBuild(claim, null, e);
            return false;
        } finally {
            sample.stop(buildTimer);
        }
    }

    /** 认领：行锁内判 dirty / 租约 → {@code gen+1} → 写租约。 */
    private Optional<Claim> claim() {
        Instant now = Instant.now(clock);
        // 对象存储里的已发布世代可能领先 DB（数据库被重置或从旧备份恢复时 gen 会重来）。
        // 版本键不可变，用已被占用的 gen 重发会让指针的 sha256 / size 描述一份不存在的正文，
        // 客户端随即整份拒绝；因此认领必须抬到已发布世代之上。
        // 指针读放在事务外：对象存储读取不该占着行锁。
        long publishedGen = pluginIndexFileService.readPluginIndexFilePointer().map(PluginIndexFilePointer::gen).orElse(0L);
        Optional<Claim> claimed = transactionTemplate.execute(status -> {
            Optional<PluginIndexState> locked = pluginIndexStateRepository.lockById(STATE_ID);
            if (locked.isEmpty()) {
                return Optional.<Claim>empty();
            }
            PluginIndexState state = locked.get();
            if (!state.isDirty()) {
                return Optional.<Claim>empty();
            }
            if (state.getLeaseUntil() != null && state.getLeaseUntil().isAfter(now)) {
                // 另一个副本正在构建这一代。
                return Optional.<Claim>empty();
            }
            long gen = Math.max(state.getGen(), publishedGen) + 1;
            state.claim(gen, now.plusSeconds(leaseSeconds), owner);
            pluginIndexStateRepository.save(state);
            return Optional.of(new Claim(gen, now));
        });
        return claimed == null ? Optional.empty() : claimed;
    }

    /** 收尾：{@code markBuilt} 按裁决 D2 用认领时的 gen 与时刻重算 dirty。 */
    private void complete(Claim claim, PluginIndexFileRef ref) {
        Instant builtAt = Instant.now(clock);
        transactionTemplate.executeWithoutResult(status -> pluginIndexStateRepository.lockById(STATE_ID)
                .ifPresent(state -> {
                    state.markBuilt(claim.gen(), claim.claimedAt(), ref.key(),
                            PluginMarketContract.deriveEtag(claim.gen()), ref.size(), builtAt, null);
                    pluginIndexStateRepository.save(state);
                }));
    }

    /**
     * 失败收尾：指针不动、{@code dirty} 保持、{@code last_error} 记首条，并落一条审计。
     *
     * <p>{@code V1–V18} 是 18 条强校验的<b>稳定契约</b>，只用于"能指出是哪一条"的失败。
     * 未预期异常（对象存储抖动、NPE 之类）不占 V 码位，改用 {@code BUILD_FAILED: <Exception>}，
     * 否则运维看到 V0 会以为是某个校验条号，去设计文档里查一个不存在的条目。
     *
     * @param claim 认领上下文
     * @param error 明确命中的校验条目；{@code null} 表示未预期异常
     * @param cause 原始异常（用于兜底文案区分异常类型）
     */
    private void failBuild(Claim claim,
                           IndexValidationError error,
                           RuntimeException cause) {
        buildFailureCounter.increment();
        String lastError = error != null
                ? "V" + error.rule() + ": " + error.toChinesePhrase()
                : "BUILD_FAILED: " + (cause == null ? "UNKNOWN" : cause.getClass().getSimpleName());
        transactionTemplate.executeWithoutResult(status -> pluginIndexStateRepository.lockById(STATE_ID)
                .ifPresent(state -> {
                    state.releaseWithError(claim.claimedAt(), lastError);
                    pluginIndexStateRepository.save(state);
                }));
        try {
            auditLogService.record("system", AuditAction.PLUGIN_INDEX_BUILD_FAILED, "PLUGIN_INDEX_STATE",
                    (long) STATE_ID, null, null, null,
                    "{\"gen\":" + claim.gen() + ",\"error\":\"" + lastError.replace("\"", "'") + "\"}");
        } catch (RuntimeException e) {
            log.warn("Failed to audit the plugin index build failure: {}", e.getClass().getSimpleName());
        }
        log.warn("Plugin index generation {} not published; keeping the previous index. {}",
                claim.gen(), lastError);
    }

    private boolean isDirtyNow() {
        Boolean dirty = transactionTemplate.execute(status -> pluginIndexStateRepository.findById(STATE_ID)
                .map(PluginIndexState::isDirty)
                .orElse(Boolean.FALSE));
        return Boolean.TRUE.equals(dirty);
    }

    private static String hostName() {
        String host = System.getenv("HOSTNAME");
        if (host == null || host.isBlank()) {
            host = "dshhub";
        }
        return host.length() > 40 ? host.substring(0, 40) : host;
    }

    /** 一次认领的上下文：认领到的世代号与认领时刻（收尾时按它们重算 dirty）。 */
    private record Claim(long gen, Instant claimedAt) {
    }

    /** 诊断用：当前租约持有者是否是自己（不含敏感信息）。 */
    Optional<Long> leasedGeneration() {
        return pluginIndexStateRepository.findById(STATE_ID)
                .filter(state -> owner.equals(state.getLeaseOwner()))
                .map(PluginIndexState::getGen);
    }
}
