package com.iflytek.dshhub.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 全局调度基础设施。
 *
 * <p>{@code taskScheduler} 这个 Bean 是**刻意显式声明**的，不是冗余：Spring 在
 * {@code @Scheduled} 未指定 {@code scheduler} 时会去找**唯一的** {@link org.springframework.scheduling.TaskScheduler} Bean；
 * 找不到就退回到内置的单线程调度器。插件提交 worker 需要自己的调度线程（见
 * {@link PluginSubmissionSchedulingConfig}），一旦容器里出现第二个 {@code TaskScheduler} 类型 Bean 而没有
 * 名为 {@code taskScheduler} 的那个，既有 14 个 {@code @Scheduled}（含技能扫描派发）的落点就会随解析规则漂移。
 * 因此这里把"默认池"固定成一个具名 Bean，谁都不许把它替换掉。
 *
 * <p>语义与 Spring Boot 自动配置的默认值一致：单线程、线程名前缀 {@code scheduling-}，
 * 只多了 {@code spring.task.scheduling.*} 的可配置性，不改变既有任务的串行语义。
 */
@Configuration
@ConditionalOnProperty(prefix = "dshhub.scheduling", name = "enabled",
        havingValue = "true", matchIfMissing = true)
@EnableScheduling
public class SchedulingConfig {

    /** 默认调度池的 Bean 名；Spring 解析未指定 {@code scheduler} 的 {@code @Scheduled} 时优先按此名查找。 */
    public static final String DEFAULT_SCHEDULER_BEAN_NAME = "taskScheduler";

    /**
     * 共享调度池：所有未显式指定 {@code scheduler} 的 {@code @Scheduled} 都落在这里。
     *
     * <p>刻意保持单线程——既有任务都是毫秒级的派发/清扫，串行是现有行为，不做并发化。
     */
    @Bean(name = DEFAULT_SCHEDULER_BEAN_NAME)
    public ThreadPoolTaskScheduler taskScheduler(
            @Value("${spring.task.scheduling.pool.size:1}") int poolSize,
            @Value("${spring.task.scheduling.thread-name-prefix:scheduling-}") String threadNamePrefix) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(Math.max(poolSize, 1));
        scheduler.setThreadNamePrefix(threadNamePrefix);
        return scheduler;
    }
}
