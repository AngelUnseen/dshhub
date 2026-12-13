package com.scb.dshhub.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 构建 worker 的私有调度器。
 *
 * <p>不能复用 {@code pluginSubmissionTaskScheduler}：那是个 1 线程池，一次构建要占住它
 * 1–4 分钟，期间代发与扫描全部停摆——一个慢构建会把别人的发布卡住。构建是分钟级的、
 * 完全独立的一条链，给它自己的线程是成本最低的隔离。
 *
 * <p><b>无条件注册</b>：这里曾按 {@code dshhub.plugin.build.enabled} 条件化，与 worker 的
 * 注册条件成对。开关删除后必须一起放开——少了这个调度器，{@code PluginBuildWorker} 的
 * {@code @Scheduled} 会退回默认调度器，慢构建又会去挤别人；只放开一半的后果比不放开更难查。
 */
@Configuration
public class PluginBuildSchedulingConfig {

    public static final String SCHEDULER_BEAN_NAME = "pluginBuildTaskScheduler";

    @Bean(name = SCHEDULER_BEAN_NAME)
    public ThreadPoolTaskScheduler pluginBuildTaskScheduler(
            @Value("${dshhub.plugin.build.scheduler-pool-size:1}") int poolSize) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        // worker 自身串行：builder 一次只跑一个构建，多线程只会让多个批次互相抢租约。
        scheduler.setPoolSize(Math.max(poolSize, 1));
        scheduler.setThreadNamePrefix("plugin-build-scheduler-");
        // 停机不等待：未完成的构建靠租约过期重新投递，停机不该被一条 4 分钟的任务拖住。
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setDaemon(true);
        return scheduler;
    }
}
