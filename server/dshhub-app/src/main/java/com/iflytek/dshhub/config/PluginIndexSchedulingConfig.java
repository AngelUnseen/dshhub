package com.iflytek.dshhub.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 索引重建 worker 的**私有调度器**（裁决 D9，design §4.3）。
 *
 * <p>为什么必须单独一个池：{@code PluginIndexRebuildWorker.runOnce} 可能连续跑两轮
 * （构建期间又被标脏），每轮要查库 + 分发来源探测（整体预算 {@code PT20S}）+ 一次 PUT。
 * 默认调度池是单线程的，混用会把既有 14 个 {@code @Scheduled}（含 5s 的
 * {@code ScanTaskOutboxDispatcher}）全部饿死——那是既有链路回归。
 *
 * <p>与插件提交 worker 的池也刻意分开：提交 worker 一条最长 130s（扫描读超时），
 * 两者共享池会让"索引该更新了"排在一条扫描后面，直接破坏 2 分钟的发布时延承诺。
 */
@Configuration
@ConditionalOnProperty(prefix = "dshhub.plugin.index", name = "worker-enabled",
        havingValue = "true", matchIfMissing = true)
public class PluginIndexSchedulingConfig {

    /** 索引调度池的 Bean 名；worker 的 {@code @Scheduled} 直接引用它。 */
    public static final String SCHEDULER_BEAN_NAME = "pluginIndexTaskScheduler";

    /**
     * 索引专用调度池。默认 1 个线程：worker 自身已经用行锁把"同一代只被一个副本构建"钉死，
     * 多线程只会让多轮构建互相抢租约。
     *
     * <p>{@code waitForTasksToCompleteOnShutdown(false)} + {@code daemon}：停机时不因为一次
     * 索引 PUT 而拖延；未完成的构建靠租约过期在下一个 tick 重来，指针保持上一版继续服务。
     */
    @Bean(name = SCHEDULER_BEAN_NAME)
    public ThreadPoolTaskScheduler pluginIndexTaskScheduler(
            @Value("${dshhub.plugin.index.scheduler-pool-size:1}") int poolSize) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(Math.max(poolSize, 1));
        scheduler.setThreadNamePrefix("plugin-index-scheduler-");
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setDaemon(true);
        return scheduler;
    }
}
