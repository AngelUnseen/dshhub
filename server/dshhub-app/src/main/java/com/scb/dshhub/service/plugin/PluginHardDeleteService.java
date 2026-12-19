package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.security.SecuritySubjectType;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.metrics.DSHHubMetrics;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Removes a plugin's persisted records and schedules storage cleanup after commit. */
@Service
public class PluginHardDeleteService {
    private static final Logger log = LoggerFactory.getLogger(PluginHardDeleteService.class);

    private final PluginRepository pluginRepository;
    private final PluginVersionRepository pluginVersionRepository;
    private final PluginFileRepository pluginFileRepository;
    private final SecurityScanService securityScanService;
    private final ReviewTaskRepository reviewTaskRepository;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final ObjectStorageService objectStorageService;
    private final PluginStorageDeletionCompensationService compensationService;
    private final DSHHubMetrics metrics;

    public PluginHardDeleteService(PluginRepository pluginRepository, PluginVersionRepository pluginVersionRepository,
                                   PluginFileRepository pluginFileRepository,
                                   SecurityScanService securityScanService,
                                   ReviewTaskRepository reviewTaskRepository,
                                   AuditLogService auditLogService, RequestIdAccessor requestIdAccessor,
                                   ObjectStorageService objectStorageService,
                                   PluginStorageDeletionCompensationService compensationService,
                                   DSHHubMetrics metrics) {
        this.pluginRepository = pluginRepository;
        this.pluginVersionRepository = pluginVersionRepository;
        this.pluginFileRepository = pluginFileRepository;
        this.securityScanService = securityScanService;
        this.reviewTaskRepository = reviewTaskRepository;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.objectStorageService = objectStorageService;
        this.compensationService = compensationService;
        this.metrics = metrics;
    }

    @Transactional
    public void hardDeletePlugin(Plugin plugin, String namespace, String actorId,
                                 String clientIp, String userAgent) {
        List<String> storageKeys = new ArrayList<>();
        List<PluginVersion> versions = pluginVersionRepository.findByPluginId(plugin.getId());
        for (PluginVersion version : versions) {
            // 三类键：产物整包、源码快照、逐文件对象；行先删，键后删。
            // 源码快照按 versionId 推导（没有专属列），未构建过的版本删它是幂等 no-op。
            storageKeys.add(version.getTarballKey());
            storageKeys.add(PluginMarketContract.sourceObjectKey(version.getId()));
            for (PluginFile file : pluginFileRepository.findByVersionId(version.getId())) {
                storageKeys.add(file.getStorageKey());
            }
            pluginFileRepository.deleteByVersionId(version.getId());
            reviewTaskRepository.deleteBySubjectTypeAndSubjectVersionId(ReviewSubjectType.PLUGIN_VERSION, version.getId());
            // 与技能侧硬删除同一条收尾：审计行随版本一起物理删除，不留下无主的扫描记录。
            securityScanService.hardDeleteByVersionId(version.getId(), SecuritySubjectType.PLUGIN_VERSION);
            pluginVersionRepository.save(version);
        }
        pluginVersionRepository.flush();
        storageKeys.add(plugin.getActiveAvatarId());

        plugin.clearLatestVersion();
        pluginRepository.save(plugin);
        pluginVersionRepository.flush();
        pluginRepository.flush();
        reviewTaskRepository.deleteBySubjectTypeAndSubjectId(ReviewSubjectType.PLUGIN_VERSION, plugin.getId());
        pluginRepository.delete(plugin);
        pluginRepository.flush();
        // 提交后清理：在事务内先取出标识，回调执行时插件行已物理删除，实体为游离态。
        deleteStorageAfterCommit(plugin.getId(), namespace, plugin.getSlug(), storageKeys);

        auditLogService.record(
                actorId,
                AuditAction.DELETE_PLUGIN_HARD,
                "PLUGIN", plugin.getId(),
                requestIdAccessor.current(),
                clientIp,
                userAgent,
                toAuditPayload(plugin));
    }

    private void deleteStorageAfterCommit(Long pluginId, String namespace, String slug, List<String> storageKeys) {
        List<String> keys = storageKeys.stream()
                .filter(key -> key != null && !key.isBlank()).distinct().toList();
        if (keys.isEmpty()) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteStorage(pluginId, namespace, slug, keys);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteStorage(pluginId, namespace, slug, keys);
            }
        });
    }

    private void deleteStorage(Long pluginId, String namespace, String slug, List<String> keys) {
        try {
            objectStorageService.deleteObjects(keys);
        } catch (RuntimeException e) {
            // 与技能侧同一口径：业务事务已提交，清理失败不回抛，但必须落补偿供定时任务重试。
            // 补偿记录本身写失败时仍有 error 日志与指标兜底，不因此回抛给调用方。
            log.error("Failed to delete plugin storage after commit: keyCount={}", keys.size(), e);
            metrics.incrementStorageAccessFailure("plugin.hardDelete.cleanup");
            recordCompensation(pluginId, namespace, slug, keys, e);
        }
    }

    private void recordCompensation(Long pluginId, String namespace, String slug,
                                    List<String> keys, RuntimeException failure) {
        try {
            compensationService.recordFailure(pluginId, namespace, slug, keys, failure.getMessage());
        } catch (RuntimeException recordFailure) {
            log.error("Failed to persist plugin storage deletion compensation: pluginId={}, keyCount={}",
                    pluginId, keys.size(), recordFailure);
        }
    }

    private String toAuditPayload(Plugin plugin) {
        return AuditDetail.builder()
                .put("namespaceId", plugin.getNamespaceId())
                .put("slug", plugin.getSlug())
                .put("packageName", plugin.getPackageName())
                .build();
    }
}
