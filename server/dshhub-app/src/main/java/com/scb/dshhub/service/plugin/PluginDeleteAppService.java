package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.storage.ObjectStorageService;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Orchestrates the API-facing hard-delete flow for whole plugins.
 *
 * <p>删除是彻底删除：插件行、版本、提交、扫描报告与对象存储里的制品一起清除，
 * 包名与 slug 因此可以重新使用；与技能侧 {@code SkillDeleteAppService} 同义。
 */
@Service
public class PluginDeleteAppService {

    private static final Logger log = LoggerFactory.getLogger(PluginDeleteAppService.class);

    public record DeleteResult(Long pluginId, String namespace, String slug, boolean deleted) {
    }

    private final NamespaceRepository namespaces;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginSubmitRepository submissions;
    private final ReviewTaskRepository reviewTasks;
    private final PluginIndexService index;
    private final AuditLogService audit;
    private final RequestIdAccessor requestId;
    private final ObjectStorageService objectStorage;

    public PluginDeleteAppService(NamespaceRepository namespaces, PluginRepository plugins,
                                  PluginVersionRepository versions, PluginSubmitRepository submissions,
                                  ReviewTaskRepository reviewTasks, PluginIndexService index,
                                  AuditLogService audit, RequestIdAccessor requestId,
                                  ObjectStorageService objectStorage) {
        this.namespaces = namespaces;
        this.plugins = plugins;
        this.versions = versions;
        this.submissions = submissions;
        this.reviewTasks = reviewTasks;
        this.index = index;
        this.audit = audit;
        this.requestId = requestId;
        this.objectStorage = objectStorage;
    }

    @Transactional
    public DeleteResult deletePlugin(String namespace, String slug, String actorId,
                                     AuditRequestContext auditContext) {
        String cleanNamespace = normalizeNamespace(namespace);
        if (cleanNamespace == null || cleanNamespace.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        Long namespaceId = namespaces.findBySlug(cleanNamespace)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", cleanNamespace))
                .getId();
        Plugin plugin = plugins.findLockedByNamespaceIdAndSlug(namespaceId, slug).stream()
                .findFirst()
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", slug));
        return deleteExisting(plugin, cleanNamespace, slug, actorId, auditContext);
    }

    /** 门户入口：所有者本人或平台管理员可删除自己的插件。 */
    @Transactional
    public DeleteResult deletePluginFromPortal(String namespace, String slug, String actorId,
                                               java.util.Set<String> platformRoles,
                                               AuditRequestContext auditContext) {
        String cleanNamespace = normalizeNamespace(namespace);
        if (cleanNamespace == null || cleanNamespace.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        Long namespaceId = namespaces.findBySlug(cleanNamespace)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", cleanNamespace))
                .getId();
        Plugin plugin = plugins.findLockedByNamespaceIdAndSlug(namespaceId, slug).stream()
                .findFirst()
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", slug));
        boolean platformAdmin = platformRoles != null
                && (platformRoles.contains("SUPER_ADMIN") || platformRoles.contains("SKILL_ADMIN"));
        if (!platformAdmin && !plugin.getOwnerId().equals(actorId)) {
            throw new com.scb.dshhub.domain.shared.exception.DomainForbiddenException("error.forbidden");
        }
        return deleteExisting(plugin, cleanNamespace, slug, actorId, auditContext);
    }

    /** 门户入口：按标识删除，权限同 {@link #deletePluginFromPortal}。 */
    @Transactional
    public DeleteResult deletePluginByIdFromPortal(Long pluginId, String actorId,
                                                   java.util.Set<String> platformRoles,
                                                   AuditRequestContext auditContext) {
        Plugin plugin = plugins.findById(pluginId)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", pluginId));
        boolean platformAdmin = platformRoles != null
                && (platformRoles.contains("SUPER_ADMIN") || platformRoles.contains("SKILL_ADMIN"));
        if (!platformAdmin && !plugin.getOwnerId().equals(actorId)) {
            throw new com.scb.dshhub.domain.shared.exception.DomainForbiddenException("error.forbidden");
        }
        String namespace = namespaces.findById(plugin.getNamespaceId())
                .map(item -> item.getSlug()).orElse("");
        return deleteExisting(plugin, namespace, plugin.getSlug(), actorId, auditContext);
    }

    private String normalizeNamespace(String namespace) {
        if (namespace == null) {
            return null;
        }
        return namespace.startsWith("@") ? namespace.substring(1) : namespace;
    }

    @Transactional
    public DeleteResult deletePluginById(Long pluginId, String actorId, AuditRequestContext auditContext) {
        Plugin plugin = plugins.findById(pluginId)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", pluginId));
        String namespace = namespaces.findById(plugin.getNamespaceId())
                .map(item -> item.getSlug()).orElse("");
        return deleteExisting(plugin, namespace, plugin.getSlug(), actorId, auditContext);
    }

    private DeleteResult deleteExisting(Plugin plugin, String namespace, String slug, String actorId,
                                        AuditRequestContext auditContext) {
        List<String> storageKeys = new ArrayList<>();
        versions.findByPluginId(plugin.getId()).forEach(version -> storageKeys.add(version.getTarballKey()));
        submissions.findByPluginId(plugin.getId()).forEach(item -> storageKeys.add(item.getStagedTarballKey()));
        reviewTasks.deleteBySubjectTypeAndSubjectId(ReviewSubjectType.PLUGIN_VERSION, plugin.getId());
        submissions.deleteByPluginId(plugin.getId());
        plugins.delete(plugin);
        plugins.flush();
        index.markDirty();
        deleteStorageAfterCommit(storageKeys);
        audit.record(actorId, "DELETE_PLUGIN", "PLUGIN", plugin.getId(),
                requestId.current(),
                auditContext == null ? null : auditContext.clientIp(),
                auditContext == null ? null : auditContext.userAgent(),
                AuditDetail.builder().put("namespace", namespace).put("slug", slug)
                        .put("packageName", plugin.getPackageName()).build());
        return new DeleteResult(plugin.getId(), namespace, slug, true);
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
            objectStorage.deleteObjects(keys);
        } catch (RuntimeException e) {
            log.warn("Failed to delete plugin storage after commit: keyCount={}", keys.size(), e);
        }
    }
}
