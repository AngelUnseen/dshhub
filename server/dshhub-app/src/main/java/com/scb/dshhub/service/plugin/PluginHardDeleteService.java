package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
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

    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginSubmitRepository submissions;
    private final ReviewTaskRepository reviews;
    private final AuditLogService audit;
    private final RequestIdAccessor requestId;
    private final ObjectStorageService storage;

    public PluginHardDeleteService(PluginRepository plugins, PluginVersionRepository versions,
                                   PluginSubmitRepository submissions, ReviewTaskRepository reviews,
                                   AuditLogService audit, RequestIdAccessor requestId,
                                   ObjectStorageService storage) {
        this.plugins = plugins;
        this.versions = versions;
        this.submissions = submissions;
        this.reviews = reviews;
        this.audit = audit;
        this.requestId = requestId;
        this.storage = storage;
    }

    @Transactional
    public void hardDeletePlugin(Plugin plugin, String namespace, String actorId,
                                 String clientIp, String userAgent) {
        List<String> storageKeys = new ArrayList<>();
        versions.findByPluginId(plugin.getId()).forEach(version -> {
            storageKeys.add(version.getTarballKey());
            reviews.deleteBySubjectTypeAndSubjectVersionId(ReviewSubjectType.PLUGIN_VERSION, version.getId());
            version.detachScanReport();
            versions.save(version);
        });
        submissions.findByPluginId(plugin.getId())
                .forEach(submission -> storageKeys.add(submission.getStagedTarballKey()));
        storageKeys.add(plugin.getIconKey());

        plugin.clearLatestVersion();
        plugins.save(plugin);
        versions.flush();
        plugins.flush();
        reviews.deleteBySubjectTypeAndSubjectId(ReviewSubjectType.PLUGIN_VERSION, plugin.getId());
        submissions.deleteByPluginId(plugin.getId());
        plugins.delete(plugin);
        plugins.flush();
        deleteStorageAfterCommit(storageKeys);

        audit.record(actorId, "DELETE_PLUGIN", "PLUGIN", plugin.getId(), requestId.current(),
                clientIp, userAgent,
                AuditDetail.builder().put("namespace", namespace).put("slug", plugin.getSlug())
                        .put("packageName", plugin.getPackageName()).build());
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
            storage.deleteObjects(keys);
        } catch (RuntimeException e) {
            log.warn("Failed to delete plugin storage after commit: keyCount={}", keys.size(), e);
        }
    }
}
