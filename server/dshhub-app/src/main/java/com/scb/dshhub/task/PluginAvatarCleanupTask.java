package com.scb.dshhub.task;

import com.scb.dshhub.infra.jpa.PluginAvatarUploadJpaRepository;
import com.scb.dshhub.storage.ObjectStorageService;
import java.time.Instant;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 清理未被任何版本引用的过期插件头像暂存。
 *
 * <p>与技能侧 {@code SkillAvatarCleanupTask} 同一策略：只删 {@code plugin_version_id IS NULL}
 * 的过期行。已被版本消费的私有图是版本资产，它的生命周期跟着版本走，不在这里回收。
 * 时间与技能任务错开，避免两批对象存储删除同时打满。
 */
@Component
public class PluginAvatarCleanupTask {

    private final PluginAvatarUploadJpaRepository uploads;
    private final ObjectStorageService storage;

    public PluginAvatarCleanupTask(PluginAvatarUploadJpaRepository uploads,
                                   ObjectStorageService storage) {
        this.uploads = uploads;
        this.storage = storage;
    }

    @Scheduled(cron = "0 45 2 * * ?")
    @Transactional
    public void removeExpiredImages() {
        for (var upload : uploads.findExpired(Instant.now(), PageRequest.of(0, 100))) {
            try {
                storage.deleteObject(upload.getObjectKey());
            } catch (RuntimeException ignored) {
                // 单个对象删除失败不该让整批清理回滚；下一轮仍会命中这一行。
                continue;
            }
            upload.clearObjectKey();
        }
    }
}
