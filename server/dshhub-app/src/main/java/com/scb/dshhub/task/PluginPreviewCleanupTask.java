package com.scb.dshhub.task;

import com.scb.dshhub.service.plugin.PluginPreviewCleanupService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 过期预检对象的定时回收，与 {@code PluginStorageDeletionCompensationTask} 同频同写法。
 *
 * <p>事务边界刻意留在 {@link PluginPreviewCleanupService#purgeExpired()}：那里的
 * {@code afterCommit} 回调就是「先删库后删对象」的分界线，本方法再包一层事务只会把
 * 回调推迟到更外层，语义没有变但读起来多一层。
 */
@Component
public class PluginPreviewCleanupTask {

    private static final Logger logger = LoggerFactory.getLogger(PluginPreviewCleanupTask.class);

    private final PluginPreviewCleanupService cleanupService;

    public PluginPreviewCleanupTask(PluginPreviewCleanupService cleanupService) {
        this.cleanupService = cleanupService;
    }

    @Scheduled(fixedDelayString = "${dshhub.plugin.preview.cleanup-interval:PT10M}")
    public void purgeExpiredPreviews() {
        int purged = cleanupService.purgeExpired();
        if (purged > 0) {
            logger.info("Purged {} expired plugin preview records", purged);
        }
    }
}
