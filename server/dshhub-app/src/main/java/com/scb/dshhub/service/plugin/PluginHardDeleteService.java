package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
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
    private final PluginScanReportRepository scanReportRepository;
    private final ReviewTaskRepository reviewTaskRepository;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final ObjectStorageService objectStorageService;
    private final PluginStorageDeletionCompensationService compensationService;
    private final DSHHubMetrics metrics;

    public PluginHardDeleteService(PluginRepository pluginRepository, PluginVersionRepository pluginVersionRepository,
                                   PluginFileRepository pluginFileRepository,
                                   PluginScanReportRepository scanReportRepository,
                                   ReviewTaskRepository reviewTaskRepository,
                                   AuditLogService auditLogService, RequestIdAccessor requestIdAccessor,
                                   ObjectStorageService objectStorageService,
                                   PluginStorageDeletionCompensationService compensationService,
                                   DSHHubMetrics metrics) {
        this.pluginRepository = pluginRepository;
        this.pluginVersionRepository = pluginVersionRepository;
        this.pluginFileRepository = pluginFileRepository;
        this.scanReportRepository = scanReportRepository;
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
            // 整包与逐文件对象是两批键，都要在提交后清理；行先删，键后删。
            storageKeys.add(version.getTarballKey());
            for (PluginFile file : pluginFileRepository.findByVersionId(version.getId())) {
                storageKeys.add(file.getStorageKey());
            }
            pluginFileRepository.deleteByVersionId(version.getId());
            reviewTaskRepository.deleteBySubjectTypeAndSubjectVersionId(ReviewSubjectType.PLUGIN_VERSION, version.getId());
            // fk_plugin_version_scan_report 阻止先删报告：先断开版本的报告指针再删报告行。
            version.detachScanReport();
            pluginVersionRepository.save(version);
        }
        pluginVersionRepository.flush();
        for (PluginVersion version : versions) {
            scanReportRepository.detachVersion(version.getId());
        }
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
                "DELETE_PLUGIN",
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
