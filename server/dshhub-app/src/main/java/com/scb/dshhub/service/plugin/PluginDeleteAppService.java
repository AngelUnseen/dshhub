package com.scb.dshhub.service.plugin;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.service.AuditRequestContext;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Orchestrates the API-facing hard-delete flow for whole plugins.
 *
 * <p>删除是彻底删除：插件行、版本、提交、扫描报告与对象存储里的制品一起清除，
 * 包名与 slug 因此可以重新使用；与技能侧 {@code SkillDeleteAppService} 同义。
 */
@Service
public class PluginDeleteAppService {

    public record DeleteResult(Long pluginId, String namespace, String slug, boolean deleted) {
    }

    private final NamespaceRepository namespaceRepository;
    private final PluginRepository pluginRepository;
    private final PluginIndexService pluginIndexService;
    private final PluginHardDeleteService pluginHardDeleteService;
    private final PluginOwnerAccessPolicy ownerAccess;

    public PluginDeleteAppService(NamespaceRepository namespaceRepository, PluginRepository pluginRepository,
                                  PluginIndexService pluginIndexService,
                                  PluginHardDeleteService pluginHardDeleteService,
                                  PluginOwnerAccessPolicy ownerAccess) {
        this.namespaceRepository = namespaceRepository;
        this.pluginRepository = pluginRepository;
        this.pluginIndexService = pluginIndexService;
        this.pluginHardDeleteService = pluginHardDeleteService;
        this.ownerAccess = ownerAccess;
    }

    @Transactional
    public DeleteResult deletePlugin(String namespace, String slug, String actorId,
                                     AuditRequestContext auditContext) {
        String cleanNamespace = normalizeNamespace(namespace);
        if (cleanNamespace == null || cleanNamespace.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        return findPlugin(cleanNamespace, slug)
                .map(plugin -> deleteExistingPlugin(plugin, cleanNamespace, slug, actorId,
                        auditContext, false, null))
                .orElseGet(() -> new DeleteResult(null, cleanNamespace, slug, false));
    }

    /** 门户入口：所有者本人或平台管理员可删除自己的插件。 */
    @Transactional
    public DeleteResult deletePluginFromPortal(String namespace, String slug,
                                               PlatformPrincipal principal,
                                               AuditRequestContext auditContext) {
        String cleanNamespace = normalizeNamespace(namespace);
        if (cleanNamespace == null || cleanNamespace.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        return findPlugin(cleanNamespace, slug)
                .map(plugin -> deleteExistingPlugin(plugin, cleanNamespace, slug,
                        principal == null ? null : principal.userId(), auditContext, true, principal))
                .orElseGet(() -> new DeleteResult(null, cleanNamespace, slug, false));
    }

    /** 门户入口：按标识删除，权限同 {@link #deletePluginFromPortal}。 */
    @Transactional
    public DeleteResult deletePluginByIdFromPortal(Long pluginId,
                                                   PlatformPrincipal principal,
                                                   AuditRequestContext auditContext) {
        Plugin plugin = pluginRepository.findById(pluginId)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", pluginId));
        String namespace = namespaceRepository.findById(plugin.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.notFound", plugin.getNamespaceId()))
                .getSlug();
        return deleteExistingPlugin(plugin, namespace, plugin.getSlug(),
                principal == null ? null : principal.userId(), auditContext, true, principal);
    }

    private Optional<Plugin> findPlugin(String namespace, String slug) {
        return namespaceRepository.findBySlug(namespace)
                .flatMap(item -> pluginRepository.findLockedByNamespaceIdAndSlug(item.getId(), slug)
                        .stream().findFirst());
    }

    private String normalizeNamespace(String namespace) {
        if (namespace == null) {
            return null;
        }
        return namespace.startsWith("@") ? namespace.substring(1) : namespace;
    }

    @Transactional
    public DeleteResult deletePluginById(Long pluginId,
                                         String userId,
                                         AuditRequestContext auditRequestContext) {
        Plugin plugin = pluginRepository.findById(pluginId)
                .orElseThrow(() -> new DomainNotFoundException("error.plugin.notFound", pluginId));
        Namespace namespace = namespaceRepository.findById(plugin.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.notFound", plugin.getNamespaceId()));
        return deleteExistingPlugin(plugin, namespace.getSlug(), plugin.getSlug(), userId, auditRequestContext, false, null);
    }

    private DeleteResult deleteExistingPlugin(Plugin plugin,
                                              String namespace,
                                              String slug,
                                              String userId,
                                              AuditRequestContext auditContext,
                                              boolean enforcePortalOwnership,
                                              PlatformPrincipal principal) {
        if (enforcePortalOwnership && !canDeleteFromPortal(plugin, principal)) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (principal == null || !principal.platformRoles().contains("SKILL_ADMIN")) {
            ownerAccess.assertCanWrite(plugin, userId,
                    principal == null ? Set.of() : principal.platformRoles());
        }
        pluginIndexService.markDirty();
        pluginHardDeleteService.hardDeletePlugin(
                plugin,
                namespace,
                userId,
                auditContext == null ? null : auditContext.clientIp(),
                auditContext == null ? null : auditContext.userAgent()
        );
        return new DeleteResult(plugin.getId(), namespace, slug, true);
    }

    private boolean canDeleteFromPortal(Plugin plugin, PlatformPrincipal principal) {
        if (principal == null) {
            return false;
        }
        return principal.platformRoles().contains("SUPER_ADMIN")
                || principal.userId().equals(plugin.getOwnerId());
    }
}
