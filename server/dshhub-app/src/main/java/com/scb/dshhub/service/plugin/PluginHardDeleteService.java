package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.plugin.*;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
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
    private final PluginSubmitRepository pluginSubmitRepository;
    private final ReviewTaskRepository reviewTaskRepository;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final ObjectStorageService objectStorageService;

    public PluginHardDeleteService(PluginRepository pluginRepository, PluginVersionRepository pluginVersionRepository,
                                   PluginSubmitRepository pluginSubmitRepository, ReviewTaskRepository reviewTaskRepository,
                                   AuditLogService auditLogService, RequestIdAccessor requestIdAccessor,
                                   ObjectStorageService objectStorageService) {
        this.pluginRepository = pluginRepository;
        this.pluginVersionRepository = pluginVersionRepository;
        this.pluginSubmitRepository = pluginSubmitRepository;
        this.reviewTaskRepository = reviewTaskRepository;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.objectStorageService = objectStorageService;
    }

    @Transactional
    public void hardDeletePlugin(Plugin plugin, String namespace, String actorId,
                                 String clientIp, String userAgent) {
        List<String> storageKeys = new ArrayList<>();
        List<PluginVersion> versions = pluginVersionRepository.findByPluginId(plugin.getId());
        versions.forEach(version -> {
            storageKeys.add(version.getTarballKey());
            reviewTaskRepository.deleteBySubjectTypeAndSubjectVersionId(ReviewSubjectType.PLUGIN_VERSION, version.getId());
            version.detachScanReport();
            pluginVersionRepository.save(version);
        });
        pluginSubmitRepository.findByPluginId(plugin.getId())
                .forEach(submission -> storageKeys.add(submission.getStagedTarballKey()));
        storageKeys.add(plugin.getIconKey());

        plugin.clearLatestVersion();
        pluginRepository.save(plugin);
        pluginVersionRepository.flush();
        pluginRepository.flush();
        reviewTaskRepository.deleteBySubjectTypeAndSubjectId(ReviewSubjectType.PLUGIN_VERSION, plugin.getId());
        pluginSubmitRepository.deleteByPluginId(plugin.getId());
        pluginRepository.delete(plugin);
        pluginRepository.flush();
        deleteStorageAfterCommit(storageKeys);

        auditLogService.record(
                actorId,
                "DELETE_PLUGIN",
                "PLUGIN", plugin.getId(),
                requestIdAccessor.current(),
                clientIp,
                userAgent,
                toAuditPayload(plugin));
    }

    private void deleteStorageAfterCommit(List<String> storageKeys) {
        List<String> keys = storageKeys.stream()
                .filter(key -> key != null && !key.isBlank()).distinct().toList();
        if (keys.isEmpty()) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteStorage(keys);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteStorage(keys);
            }
        });
    }

    private void deleteStorage(List<String> keys) {
        try {
            objectStorageService.deleteObjects(keys);
        } catch (RuntimeException e) {
            log.warn("Failed to delete plugin storage after commit: keyCount={}", keys.size(), e);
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
