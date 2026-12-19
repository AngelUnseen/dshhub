package com.scb.dshhub.domain.plugin.source;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 单次索引构建的探测记忆化与总预算；**绝不跨构建缓存**（design §8.1.1 工程约束表）。
 *
 * <p>三条工程约束在这里落地：
 * <ol>
 *   <li><b>记忆化</b>：同一 {@code name@version} 单次构建内只探一次，用
 *       {@link ConcurrentHashMap#computeIfAbsent} 保证并发下也只探一次（不是"先 get 再 put"）；</li>
 *   <li><b>总预算</b>：整体 {@code PT20S} 覆盖全量条目，超预算直接返回
 *       {@code Unavailable("BUDGET_EXHAUSTED")}，让构建失败而不是把构建拖成分钟级；</li>
 *   <li><b>有界并发</b>：{@link #concurrency()} 由调用方（worker）按信号量施加，
 *       上下文本身只声明上限。</li>
 * </ol>
 *
 * <p>不做跨构建缓存是刻意的：那会让"镜像刚补好制品"晚一个 TTL 才生效，
 * 也会把 401 这类可修复错误粘住。
 */
public final class ProbeContext {

    /** 超预算的原因码；由 {@link DistributionSource.Unavailable} 携带。 */
    public static final String BUDGET_EXHAUSTED = "BUDGET_EXHAUSTED";

    /** 缺少包名时无法探测 registry 的原因码（只有 2 参重载会走到）。 */
    public static final String PACKAGE_NAME_MISSING = "PACKAGE_NAME_MISSING";

    private final Map<String, DistributionSource> memo = new ConcurrentHashMap<>();
    private final Duration budget;
    private final int concurrency;
    private final Clock clock;
    private final Instant deadline;

    public ProbeContext(Duration budget, int concurrency) {
        this(budget, concurrency, Clock.systemUTC());
    }

    /** 可注入 {@link Clock} 的构造：单测要能在不睡觉的前提下验证预算耗尽。 */
    public ProbeContext(Duration budget, int concurrency, Clock clock) {
        if (budget == null || budget.isNegative() || budget.isZero()) {
            throw new IllegalArgumentException("budget must be positive");
        }
        if (concurrency <= 0) {
            throw new IllegalArgumentException("concurrency must be positive");
        }
        if (clock == null) {
            throw new IllegalArgumentException("clock must not be null");
        }
        this.budget = budget;
        this.concurrency = concurrency;
        // 时钟必须留成字段：deadline 与 remaining() 必须用**同一个**时钟，
        // 否则注入 Clock.fixed 后 remaining() 会拿系统时间去减冻结的 deadline，
        // 刚创建的上下文立刻被判成"预算耗尽"，全部来源变成 Unavailable。
        this.clock = clock;
        this.deadline = Instant.now(clock).plus(budget);
    }

    /** 记忆化表视图（只读语义：调用方不应直接改写，写入走 {@link #computeIfAbsent}）。 */
    public Map<String, DistributionSource> memo() {
        return memo;
    }

    public Duration budget() {
        return budget;
    }

    public int concurrency() {
        return concurrency;
    }

    public Instant deadline() {
        return deadline;
    }

    /** 剩余预算；耗尽时为 {@link Duration#ZERO}，绝不为负。 */
    public Duration remaining() {
        Duration left = Duration.between(Instant.now(clock), deadline);
        return left.isNegative() ? Duration.ZERO : left;
    }

    public boolean exhausted() {
        return remaining().isZero();
    }

    /** 读取已记忆化的判定结果；未探测过返回 {@link Optional#empty()}。 */
    public Optional<DistributionSource> cached(String key) {
        return Optional.ofNullable(memo.get(key));
    }

    /**
     * 记忆化入口：同一 {@code key} 只执行一次 {@code probe}。
     *
     * <p>超预算时**不执行** {@code probe}，直接返回 {@code BUDGET_EXHAUSTED}，
     * 且该结果照样进记忆化表（同一构建内不再重复尝试，避免每个条目都等一次超时）。
     */
    public DistributionSource computeIfAbsent(String key, Function<String, DistributionSource> probe) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("probe key must not be blank");
        }
        if (probe == null) {
            throw new IllegalArgumentException("probe function must not be null");
        }
        return memo.computeIfAbsent(key, k -> {
            if (exhausted()) {
                return new DistributionSource.Unavailable(BUDGET_EXHAUSTED);
            }
            DistributionSource resolved = probe.apply(k);
            return resolved == null
                    ? new DistributionSource.Unavailable(BUDGET_EXHAUSTED)
                    : resolved;
        });
    }

    /** 是否已记忆化某个键；便于断言"只探一次"。 */
    public boolean contains(String key) {
        return memo.containsKey(key);
    }
}
