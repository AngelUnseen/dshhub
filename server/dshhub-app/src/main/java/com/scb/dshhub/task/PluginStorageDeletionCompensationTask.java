package com.scb.dshhub.task;

import com.scb.dshhub.service.plugin.PluginStorageDeletionCompensationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 重试插件硬删除后遗留的对象存储清理，与 {@code SkillStorageDeletionCompensationTask} 同频。
 */
@Component
public class PluginStorageDeletionCompensationTask {

    private static final Logger logger = LoggerFactory.getLogger(PluginStorageDeletionCompensationTask.class);

    private final PluginStorageDeletionCompensationService compensationService;

    public PluginStorageDeletionCompensationTask(
            PluginStorageDeletionCompensationService compensationService) {
        this.compensationService = compensationService;
    }

    @Scheduled(fixedDelay = 300000)
    @Transactional
    public void retryPendingCleanup() {
        int retried = compensationService.retryPendingCleanup();
        if (retried > 0) {
            logger.info("Retried {} pending plugin hard-delete storage cleanup records", retried);
        }
    }
}
