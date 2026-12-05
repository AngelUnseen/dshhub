package com.scb.dshhub.service.plugin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * 插件索引的异步派发，与技能侧的 {@code LabelSearchSyncService} 同形：
 * 两者职责都只有一个——事务提交后，把「派生数据已过期」交给异步线程去处理。
 *
 * <p>为什么单独一个 bean 而不是在 {@link PluginIndexService} 上加 {@code @Async} 方法：
 * {@code @Async} 只在跨 bean 调用时经代理生效，同一个 bean 内部自调用会退化成同步执行。
 *
 * <p>标脏失败只记日志、不回抛：标签挂摘此时已经提交成功，不能因为索引状态行没更新就报错；
 * 下一轮治理动作会重新标脏，索引自然会追上。与技能侧「重建失败只告警不回滚业务」同一口径。
 */
@Service
public class PluginIndexSyncService {

    static final int MARK_DIRTY_MAX_ATTEMPTS = 2;

    private static final Logger log = LoggerFactory.getLogger(PluginIndexSyncService.class);

    private final PluginIndexService pluginIndexService;

    public PluginIndexSyncService(PluginIndexService pluginIndexService) {
        this.pluginIndexService = pluginIndexService;
    }

    /** 标记索引需要重建。幂等：多次调用只产出 1 份索引。 */
    @Async("dshhubEventExecutor")
    public void rebuildPlugin() {
        for (int attempt = 1; attempt <= MARK_DIRTY_MAX_ATTEMPTS; attempt++) {
            try {
                pluginIndexService.markDirty();
                return;
            } catch (RuntimeException ex) {
                if (attempt < MARK_DIRTY_MAX_ATTEMPTS) {
                    log.warn("Retrying plugin index mark-dirty after attempt {}", attempt, ex);
                    continue;
                }
                log.error("Failed to mark plugin index dirty after plugin change", ex);
            }
        }
    }
}
