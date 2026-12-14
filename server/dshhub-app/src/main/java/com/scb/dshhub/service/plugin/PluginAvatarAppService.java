package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.plugin.*;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Owner avatar edits take effect immediately, independently of version review. */
@Service
public class PluginAvatarAppService {
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entities;
    private final PluginRepository plugins;
    private final PluginOwnerAccessPolicy ownerAccess;
    private final PluginAvatarUploadService uploads;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final PluginIndexService index;
    private final PluginStorageDeletionCompensationService cleanup;

    public PluginAvatarAppService(PluginRepository plugins, PluginOwnerAccessPolicy ownerAccess,
            PluginAvatarUploadService uploads, AuditLogService audit, RequestIdAccessor requestIds,
            PluginIndexService index, PluginStorageDeletionCompensationService cleanup) {
        this.plugins = plugins;
        this.ownerAccess = ownerAccess;
        this.uploads = uploads;
        this.audit = audit;
        this.requestIds = requestIds;
        this.index = index;
        this.cleanup = cleanup;
    }

    @Transactional
    public void save(String namespace, String slug, String actor, String uploadId,
            Set<String> platformRoles, AuditRequestContext context) {
        Plugin plugin = lockOwned(namespace, slug, actor, platformRoles);
        uploads.applyIndependent(plugin, namespace, actor, uploadId, cleanup);
        plugins.save(plugin);
        record(plugin, actor, AuditAction.PLUGIN_AVATAR_SAVED, context);
        index.rebuild();
    }

    @Transactional
    public void delete(String namespace, String slug, String actor, Set<String> platformRoles,
            AuditRequestContext context) {
        Plugin plugin = lockOwned(namespace, slug, actor, platformRoles);
        if (plugin.getActiveAvatarId() == null) return;
        plugin.setActiveAvatarId(null);
        plugins.save(plugin);
        record(plugin, actor, AuditAction.PLUGIN_AVATAR_REMOVED, context);
        index.rebuild();
    }

    private Plugin lockOwned(String namespace, String slug, String actor, Set<String> roles) {
        Plugin found = plugins.findByNamespaceSlugAndSlug(namespace, slug)
                .orElseThrow(() -> new DomainNotFoundException("error.plugin.avatar.notFound"));
        Plugin plugin = plugins.findLockedById(found.getId())
                .orElseThrow(() -> new DomainNotFoundException("error.plugin.avatar.notFound"));
        if (entities != null) entities.refresh(plugin);
        if (actor == null || !Objects.equals(actor, plugin.getOwnerId()))
            throw new DomainForbiddenException("error.plugin.avatar.ownerOnly");
        ownerAccess.assertCanWrite(plugin, actor, roles == null ? Set.of() : roles);
        if (plugin.getStatus() != PluginStatus.ACTIVE || plugin.isHidden())
            throw new DomainForbiddenException("error.plugin.avatar.ownerOnly");
        return plugin;
    }

    private void record(Plugin plugin, String actor, AuditAction action, AuditRequestContext context) {
        audit.record(actor, action, "PLUGIN", plugin.getId(), requestIds.current(),
                context == null ? null : context.clientIp(), context == null ? null : context.userAgent(), null);
    }
}
