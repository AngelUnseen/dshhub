package com.scb.dshhub.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 插件提交 worker 的**私有调度器**（design §4.2）。
 *
 * <p>为什么必须给它单独一个池：{@code PluginVersionScanWorker.runOnce} / {@code PluginPublicationWorker.dispatchPublicationTasks} 在调度线程里串行处理一批版本，
 * 每条都要下载 tarball（≤120s）再调扫描器（读超时 130s），一批 20 条可以占用调度线程几十分钟。
 * 默认调度池是单线程的，混用会把 {@code ScanTaskOutboxDispatcher}（5s）等既有 {@code @Scheduled}
 * 全部饿死——那是既有链路回归。分开之后插件提交再慢也只拖自己。
 *
 * <p>worker 内部仍刻意串行：同副本并发处理会让两条提交抢同一份租约，收益为零而复杂度很高。
 */
@Configuration
@ConditionalOnProperty(prefix = "dshhub.plugin.submission", name = "worker-enabled",
        havingValue = "true", matchIfMissing = true)
public class PluginSubmitSchedulingConfig {

    /** 插件提交调度池的 Bean 名；版本扫描与代发 worker 的 {@code @Scheduled} 直接引用它。 */
    public static final String SCHEDULER_BEAN_NAME = "pluginSubmissionTaskScheduler";

    /**
     * 插件提交专用调度池。默认 1 个线程——worker 自身就是串行的，多线程只会让多个批次互相抢租约。
     *
     * <p>{@code waitForTasksToCompleteOnShutdown(false)} + {@code daemon} 是刻意的：一条正在跑的
     * 下载/扫描最长 130s，停机时不应该被它拖住；未完成的提交靠租约过期重新投递。
     */
    @Bean(name = SCHEDULER_BEAN_NAME)
    public ThreadPoolTaskScheduler pluginSubmissionTaskScheduler(
            @Value("${dshhub.plugin.submission.scheduler-pool-size:1}") int poolSize) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(Math.max(poolSize, 1));
        scheduler.setThreadNamePrefix("plugin-submission-scheduler-");
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setDaemon(true);
        return scheduler;
    }
}
