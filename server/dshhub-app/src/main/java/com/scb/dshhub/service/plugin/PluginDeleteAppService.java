package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.service.AuditRequestContext;
import java.util.List;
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

    public PluginDeleteAppService(NamespaceRepository namespaceRepository, PluginRepository pluginRepository,
                                  PluginIndexService pluginIndexService,
                                  PluginHardDeleteService pluginHardDeleteService) {
        this.namespaceRepository = namespaceRepository;
        this.pluginRepository = pluginRepository;
        this.pluginIndexService = pluginIndexService;
        this.pluginHardDeleteService = pluginHardDeleteService;
    }

    @Transactional
    public DeleteResult deletePlugin(String namespace, String slug, String actorId,
                                     AuditRequestContext auditContext) {
        String cleanNamespace = normalizeNamespace(namespace);
        if (cleanNamespace == null || cleanNamespace.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        return findPlugin(cleanNamespace, slug)
                .map(plugin -> deleteExistingPlugin(plugin, cleanNamespace, slug, actorId, auditContext))
                .orElseGet(() -> new DeleteResult(null, cleanNamespace, slug, false));
    }

    /** 门户入口：所有者本人或平台管理员可删除自己的插件。 */
    @Transactional
    public DeleteResult deletePluginFromPortal(String namespace, String slug, String actorId,
                                               Set<String> platformRoles,
                                               AuditRequestContext auditContext) {
        String cleanNamespace = normalizeNamespace(namespace);
        if (cleanNamespace == null || cleanNamespace.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        return findPlugin(cleanNamespace, slug)
                .map(plugin -> {
                    assertPortalCanDelete(plugin, actorId, platformRoles);
                    return deleteExistingPlugin(plugin, cleanNamespace, slug, actorId, auditContext);
                })
                .orElseGet(() -> new DeleteResult(null, cleanNamespace, slug, false));
    }

    /** 门户入口：按标识删除，权限同 {@link #deletePluginFromPortal}。 */
    @Transactional
    public DeleteResult deletePluginByIdFromPortal(Long pluginId, String actorId,
                                                   Set<String> platformRoles,
                                                   AuditRequestContext auditContext) {
        Plugin plugin = pluginRepository.findById(pluginId)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", pluginId));
        assertPortalCanDelete(plugin, actorId, platformRoles);
        String namespace = namespaceRepository.findById(plugin.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.notFound", plugin.getNamespaceId()))
                .getSlug();
        return deleteExistingPlugin(plugin, namespace, plugin.getSlug(), actorId, auditContext);
    }

    private Optional<Plugin> findPlugin(String namespace, String slug) {
        return namespaceRepository.findBySlug(namespace)
                .flatMap(item -> pluginRepository.findLockedByNamespaceIdAndSlug(item.getId(), slug)
                        .stream().findFirst());
    }

    private void assertPortalCanDelete(Plugin plugin, String actorId, Set<String> platformRoles) {
        if ((platformRoles == null || !platformRoles.contains("SUPER_ADMIN"))
                && !plugin.getOwnerId().equals(actorId)) {
            throw new DomainForbiddenException("error.forbidden");
        }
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
        return deleteExistingPlugin(plugin, namespace.getSlug(), plugin.getSlug(), userId, auditRequestContext);
    }

    private DeleteResult deleteExistingPlugin(Plugin plugin,
                                              String namespace,
                                              String slug,
                                              String userId,
                                              AuditRequestContext auditContext) {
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
}
