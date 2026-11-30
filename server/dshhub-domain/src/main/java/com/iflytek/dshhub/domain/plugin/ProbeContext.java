package com.iflytek.dshhub.domain.plugin;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** 单次索引构建的探测记忆化与总预算；绝不跨构建缓存。 */
public final class ProbeContext {

    private final Map<String, DistributionSource> memo = new HashMap<>();
    private final Duration budget;
    private final int concurrency;

    public ProbeContext(Duration budget, int concurrency) {
        if (budget == null || budget.isNegative() || budget.isZero()) {
            throw new IllegalArgumentException("budget must be positive");
        }
        if (concurrency <= 0) {
            throw new IllegalArgumentException("concurrency must be positive");
        }
        this.budget = budget;
        this.concurrency = concurrency;
    }

    public Map<String, DistributionSource> memo() {
        return memo;
    }

    public Duration budget() {
        return budget;
    }

    public int concurrency() {
        return concurrency;
    }
}
