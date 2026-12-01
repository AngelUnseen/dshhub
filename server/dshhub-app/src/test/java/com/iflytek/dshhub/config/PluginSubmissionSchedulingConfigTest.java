package com.iflytek.dshhub.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.dshhub.task.plugin.PluginSubmissionWorker;
import java.lang.reflect.Method;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 插件提交 worker 的调度隔离（design §4.2）。
 *
 * <p>两条必须成立的事实：
 * <ol>
 *   <li>存在一个名为 {@code pluginSubmissionTaskScheduler} 的独立 {@link ThreadPoolTaskScheduler}；</li>
 *   <li>既有 14 个未指定 {@code scheduler} 的 {@code @Scheduled} 仍落在名为 {@code taskScheduler}
 *       的默认池上——也就是说插件池<b>不是</b>容器里唯一的 {@code TaskScheduler}。</li>
 * </ol>
 * 第 2 条是这次改动的真实风险点：Spring 在"全容器只有一个 {@code TaskScheduler} 且不叫 {@code taskScheduler}"
 * 时会把所有未指定调度器的定时任务都挂到它上面，那等于把技能扫描派发塞进插件池。
 */
class PluginSubmissionSchedulingConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(SchedulingConfig.class, PluginSubmissionSchedulingConfig.class);

    @Test
    @DisplayName("a dedicated plugin scheduler bean exists with its own thread budget")
    void pluginSchedulerIsItsOwnPool() {
        runner.run(context -> {
            assertThat(context).hasBean(PluginSubmissionSchedulingConfig.SCHEDULER_BEAN_NAME);
            Object bean = context.getBean(PluginSubmissionSchedulingConfig.SCHEDULER_BEAN_NAME);
            assertThat(bean).isInstanceOf(ThreadPoolTaskScheduler.class);

            ThreadPoolTaskScheduler scheduler = (ThreadPoolTaskScheduler) bean;
            assertThat(configuredPoolSize(scheduler)).isEqualTo(1);
            assertThat(scheduler.getThreadNamePrefix()).isEqualTo("plugin-submission-scheduler-");
            assertThat(scheduler.isDaemon()).isTrue();
        });
    }

    @Test
    @DisplayName("the default taskScheduler bean still exists so existing @Scheduled stay put")
    void defaultSchedulerIsNotReplaced() {
        runner.run(context -> {
            assertThat(context).hasBean(SchedulingConfig.DEFAULT_SCHEDULER_BEAN_NAME);
            assertThat(context.getBean(SchedulingConfig.DEFAULT_SCHEDULER_BEAN_NAME))
                    .isInstanceOf(ThreadPoolTaskScheduler.class);

            TaskScheduler shared = context.getBean(SchedulingConfig.DEFAULT_SCHEDULER_BEAN_NAME,
                    TaskScheduler.class);
            TaskScheduler plugin = context.getBean(PluginSubmissionSchedulingConfig.SCHEDULER_BEAN_NAME,
                    TaskScheduler.class);
            assertThat(plugin).isNotSameAs(shared);
        });
    }

    @Test
    @DisplayName("the plugin scheduler pool size is configurable")
    void poolSizeIsConfigurable() {
        runner.withPropertyValues("dshhub.plugin.submission.scheduler-pool-size=3").run(context -> {
            ThreadPoolTaskScheduler scheduler = context.getBean(
                    PluginSubmissionSchedulingConfig.SCHEDULER_BEAN_NAME, ThreadPoolTaskScheduler.class);
            assertThat(configuredPoolSize(scheduler)).isEqualTo(3);
        });
    }

    @Test
    @DisplayName("disabling the worker also disables its scheduler")
    void disabledWorkerHasNoPluginScheduler() {
        runner.withPropertyValues("dshhub.plugin.submission.worker-enabled=false").run(context -> {
            assertThat(context).doesNotHaveBean(PluginSubmissionSchedulingConfig.SCHEDULER_BEAN_NAME);
            assertThat(context).hasBean(SchedulingConfig.DEFAULT_SCHEDULER_BEAN_NAME);
        });
    }

    @Test
    @DisplayName("PluginSubmissionWorker.runOnce is bound to the dedicated scheduler by name")
    void runOnceTargetsThePluginScheduler() throws NoSuchMethodException {
        Method runOnce = PluginSubmissionWorker.class.getMethod("runOnce");
        Scheduled scheduled = runOnce.getAnnotation(Scheduled.class);

        assertThat(scheduled).isNotNull();
        assertThat(scheduled.scheduler()).isEqualTo(PluginSubmissionSchedulingConfig.SCHEDULER_BEAN_NAME);
        assertThat(scheduled.scheduler()).isEqualTo("pluginSubmissionTaskScheduler");
        assertThat(scheduled.fixedDelayString()).contains("dshhub.plugin.submission.interval-ms");
        assertThat(scheduled.fixedDelay()).isEqualTo(-1L);
        assertThat(scheduled.cron()).isEmpty();
    }

    @Test
    @DisplayName("no other @Scheduled in the worker accidentally relies on the default pool")
    void everyScheduledMethodInTheWorkerUsesThePluginScheduler() {
        for (Method method : PluginSubmissionWorker.class.getDeclaredMethods()) {
            Scheduled scheduled = method.getAnnotation(Scheduled.class);
            if (scheduled == null) {
                continue;
            }
            assertThat(scheduled.scheduler())
                    .as("@Scheduled on %s must name the plugin scheduler", method.getName())
                    .isEqualTo(PluginSubmissionSchedulingConfig.SCHEDULER_BEAN_NAME);
        }
    }

    @Test
    @DisplayName("a non-positive pool size is clamped to one instead of producing a dead scheduler")
    void poolSizeIsClampedToAtLeastOne() {
        runner.withPropertyValues("dshhub.plugin.submission.scheduler-pool-size=0").run(context -> {
            ThreadPoolTaskScheduler scheduler = context.getBean(
                    PluginSubmissionSchedulingConfig.SCHEDULER_BEAN_NAME, ThreadPoolTaskScheduler.class);
            assertThat(configuredPoolSize(scheduler)).isEqualTo(1);
        });
    }

    /**
     * 读**配置值**而不是 {@code getPoolSize()}。
     *
     * <p>{@code ThreadPoolTaskScheduler.getPoolSize()} 委托给 {@code ScheduledThreadPoolExecutor#getPoolSize()}，
     * 那是"当前已存在的工作线程数"——核心线程是懒创建的，一个任务都没提交时它恒为 0。
     * 断言 0 会写成假失败，断言"等于 1"则永远拿不到。真正的配置值在核心池大小上。
     */
    private static int configuredPoolSize(ThreadPoolTaskScheduler scheduler) {
        return scheduler.getScheduledThreadPoolExecutor().getCorePoolSize();
    }
}
