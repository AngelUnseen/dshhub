package com.scb.dshhub.domain.plugin.source;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 探测上下文的两条工程约束（design §8.1.1）：记忆化只探一次、超预算立即失败。
 *
 * <p>两条都不能"看起来对"：
 * <ol>
 *   <li>记忆化必须是 {@code computeIfAbsent} 语义——先 get 再 put 在并发下会探两次，
 *       两次答案可能不一致，正是 S18 要防的"索引与详情页两个答案"；</li>
 *   <li>超预算必须返回 {@code Unavailable("BUDGET_EXHAUSTED")}，让构建失败，
 *       而不是继续把构建拖成分钟级。</li>
 * </ol>
 */
class ProbeContextMemoizationTest {

    @Test
    @DisplayName("同一 key 只探一次；不同 key 各探一次")
    void memoizesEachKeyOnce() {
        ProbeContext ctx = new ProbeContext(Duration.ofSeconds(20), 8);
        int[] probes = {0};

        DistributionSource first = ctx.computeIfAbsent("@team/bar@1.0.0", key -> {
            probes[0]++;
            return new DistributionSource.Npm("https://npm.example.com", "@team/bar", "1.0.0");
        });
        DistributionSource second = ctx.computeIfAbsent("@team/bar@1.0.0", key -> {
            probes[0]++;
            return new DistributionSource.Unavailable("SHOULD_NOT_HAPPEN");
        });
        ctx.computeIfAbsent("@team/baz@2.0.0", key -> {
            probes[0]++;
            return new DistributionSource.Git("https://git.example.com/baz.git", "0".repeat(40));
        });

        assertThat(probes[0]).isEqualTo(2);
        assertThat(second).isSameAs(first);
        assertThat(ctx.memo()).hasSize(2);
        assertThat(ctx.contains("@team/bar@1.0.0")).isTrue();
        assertThat(ctx.cached("@team/bar@1.0.0")).isPresent();
    }

    @Test
    @DisplayName("预算耗尽后不再执行探测，直接返回 BUDGET_EXHAUSTED")
    void returnsBudgetExhaustedWithoutProbingWhenDeadlinePassed() {
        // 固定时钟 + 负预算不可能（构造会拒绝），因此用一个已经到期的上下文：
        // 构造时预算 1 秒，但时钟被拨到 2 秒后 → remaining() 归零。
        MutableClock clock = new MutableClock(Instant.parse("2026-11-25T10:00:00Z"));
        ProbeContext ctx = new ProbeContext(Duration.ofSeconds(1), 8, clock);
        clock.advance(Duration.ofSeconds(2));

        int[] probes = {0};
        DistributionSource resolved = ctx.computeIfAbsent("@team/bar@1.0.0", key -> {
            probes[0]++;
            return new DistributionSource.Npm("https://npm.example.com", "@team/bar", "1.0.0");
        });

        assertThat(probes[0]).isZero();
        assertThat(resolved).isInstanceOf(DistributionSource.Unavailable.class);
        assertThat(((DistributionSource.Unavailable) resolved).reasonCode()).isEqualTo("BUDGET_EXHAUSTED");
        assertThat(ctx.exhausted()).isTrue();
        assertThat(ctx.remaining()).isZero();
        // 耗尽的结果同样进记忆化表，同一构建内不再重复尝试。
        assertThat(ctx.computeIfAbsent("@team/bar@1.0.0",
                key -> new DistributionSource.Npm("https://npm.example.com", "@team/bar", "1.0.0")))
                .isSameAs(resolved);
    }

    @Test
    @DisplayName("冻结时钟下预算不耗尽：deadline 与 remaining() 必须用同一个 Clock")
    void honoursTheInjectedClockWhenDecidingTheBudget() {
        // 回归：deadline 用注入 clock 算、remaining() 用 Instant.now() 系统时间算时，
        // 一个"刚创建、预算 20s、时钟冻结在 2026-01-01"的上下文会立刻被判成耗尽，
        // 于是全部来源变成 Unavailable(BUDGET_EXHAUSTED) → 每次构建都失败。
        Clock frozen = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        ProbeContext ctx = new ProbeContext(Duration.ofSeconds(20), 8, frozen);

        assertThat(ctx.exhausted()).isFalse();
        assertThat(ctx.remaining()).isEqualTo(Duration.ofSeconds(20));
        assertThat(ctx.remaining()).isPositive();
        assertThat(ctx.deadline()).isEqualTo(Instant.parse("2026-01-01T00:00:20Z"));
        // 预算未被误判耗尽 ⇒ 探测真的会执行。
        DistributionSource resolved = ctx.computeIfAbsent("@team/bar@1.0.0",
                key -> new DistributionSource.Npm("https://npm.example.com", "@team/bar", "1.0.0"));
        assertThat(resolved).isInstanceOf(DistributionSource.Npm.class);
    }

    @Test
    @DisplayName("probe 返回 null 不允许：按预算耗尽处理，绝不产生 null 来源")
    void treatsNullProbeResultAsUnavailable() {
        ProbeContext ctx = new ProbeContext(Duration.ofSeconds(20), 8);
        DistributionSource resolved = ctx.computeIfAbsent("@team/bar@1.0.0", key -> null);
        assertThat(resolved).isInstanceOf(DistributionSource.Unavailable.class);
    }

    /** 可前进的时钟：用来在不 sleep 的前提下验证预算耗尽。 */
    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant start) {
            this.instant = start;
        }

        private void advance(Duration duration) {
            this.instant = this.instant.plus(duration);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
