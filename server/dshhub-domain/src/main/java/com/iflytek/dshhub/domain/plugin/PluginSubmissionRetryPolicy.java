package com.iflytek.dshhub.domain.plugin;

import java.time.Duration;

/**
 * 提交侧唯一的重试计数与退避规则（design §5.3 补充规则）。
 *
 * <p>退避是 {@code 2^n} 秒、上限 5 分钟；{@code maxAttempts} 默认 5，耗尽一律终态——
 * 不允许无限重试，否则一条坏包会永久占用 worker。
 * 版本侧的 {@code publish_attempt} 只是镜像状态，不参与这里的计数。
 */
public final class PluginSubmissionRetryPolicy {

    public static final int DEFAULT_MAX_ATTEMPTS = 5;

    public static final Duration MAX_BACKOFF = Duration.ofMinutes(5);

    private final int maxAttempts;

    public PluginSubmissionRetryPolicy(int maxAttempts) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1");
        }
        this.maxAttempts = maxAttempts;
    }

    public static PluginSubmissionRetryPolicy defaults() {
        return new PluginSubmissionRetryPolicy(DEFAULT_MAX_ATTEMPTS);
    }

    public int maxAttempts() {
        return maxAttempts;
    }

    /** 已用尽（含刚好用尽）时的判定：{@code attemptCount >= maxAttempts}。 */
    public boolean exhausted(int attemptCount) {
        return attemptCount >= maxAttempts;
    }

    /**
     * 第 {@code attemptCount} 次尝试失败后的等待时长：{@code 2^n} 秒，上限
     * {@link #MAX_BACKOFF}。{@code attemptCount <= 0} 按 1 次计算，避免零等待热循环。
     */
    public Duration backoff(int attemptCount) {
        int exponent = Math.min(Math.max(attemptCount, 1), 16);
        long seconds = 1L << exponent;
        Duration candidate = Duration.ofSeconds(seconds);
        return candidate.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : candidate;
    }
}
