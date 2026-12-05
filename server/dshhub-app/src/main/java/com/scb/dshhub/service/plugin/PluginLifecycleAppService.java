package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.dto.PluginLifecycleMutationResponse;
import com.scb.dshhub.dto.PluginVersionRereleaseRequest;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Orchestrates plugin lifecycle mutations so controllers only handle transport
 * concerns and envelope assembly.
 */
@Service
public class PluginLifecycleAppService {
    private final NamespaceRepository namespaceRepository;
    private final PluginRepository pluginRepository;
    private final PluginVersionRepository pluginVersionRepository;
    private final PluginGovernanceService pluginGovernanceService;
    private final PluginRereleaseAppService pluginRereleaseAppService;
    private final PluginIndexService pluginIndexService;
    private final RequestIdAccessor requestIdAccessor;

    public PluginLifecycleAppService(NamespaceRepository namespaceRepository,
                                     PluginRepository pluginRepository,
                                     PluginVersionRepository pluginVersionRepository,
                                     PluginGovernanceService pluginGovernanceService,
                                     PluginRereleaseAppService pluginRereleaseAppService,
                                     PluginIndexService pluginIndexService,
                                     RequestIdAccessor requestIdAccessor) {
        this.namespaceRepository = namespaceRepository;
        this.pluginRepository = pluginRepository;
        this.pluginVersionRepository = pluginVersionRepository;
        this.pluginGovernanceService = pluginGovernanceService;
        this.pluginRereleaseAppService = pluginRereleaseAppService;
        this.pluginIndexService = pluginIndexService;
        this.requestIdAccessor = requestIdAccessor;
    }

    public record PluginGovernableVersion(String version, PluginVersionStatus status) {}

    @Transactional
    public PluginLifecycleMutationResponse archivePlugin(String namespace,
                                                         String slug,
                                                         AdminPluginActionRequest request,
                                                         String userId,
                                                         Map<Long, NamespaceRole> userNamespaceRoles,
                                                         AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        boolean changed = plugin.getStatus() != PluginStatus.ARCHIVED;
        Plugin archived = pluginGovernanceService.archivePlugin(
                plugin,
                userId,
                normalizeRoles(userNamespaceRoles),
                auditContext.clientIp(),
                auditContext.userAgent(),
                requestIdAccessor.current(),
                request != null ? request.reason() : null
        );
        if (changed) {
            pluginIndexService.markDirty();
        }
        return new PluginLifecycleMutationResponse(archived.getId(), null, "ARCHIVE", archived.getStatus().name());
    }

    @Transactional
    public PluginLifecycleMutationResponse unarchivePlugin(String namespace,
                                                           String slug,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNamespaceRoles,
                                                           AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        boolean changed = plugin.getStatus() == PluginStatus.ARCHIVED;
        Plugin restored = pluginGovernanceService.unarchivePlugin(
                plugin,
                userId,
                normalizeRoles(userNamespaceRoles),
                auditContext.clientIp(),
                auditContext.userAgent(),
                requestIdAccessor.current()
        );
        if (changed) {
            pluginIndexService.markDirty();
        }
        return new PluginLifecycleMutationResponse(restored.getId(), null, "UNARCHIVE", restored.getStatus().name());
    }

    @Transactional
    public PluginLifecycleMutationResponse deleteVersion(String namespace,
                                                         String slug,
                                                         String version,
                                                         String userId,
                                                         Map<Long, NamespaceRole> userNamespaceRoles,
                                                         AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        pluginGovernanceService.deleteVersion(
                plugin,
                pluginVersion,
                userId,
                normalizeRoles(userNamespaceRoles),
                auditContext.clientIp(),
                auditContext.userAgent(),
                requestIdAccessor.current()
        );
        pluginIndexService.markDirty();
        return new PluginLifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "DELETE_VERSION", version);
    }

    @Transactional
    public PluginLifecycleMutationResponse yankVersion(String namespace,
                                                       String slug,
                                                       String version,
                                                       AdminPluginActionRequest request,
                                                       String userId,
                                                       Map<Long, NamespaceRole> userNamespaceRoles,
                                                       AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        PluginVersion yanked = pluginGovernanceService.yankVersion(
                plugin,
                pluginVersion,
                userId,
                normalizeRoles(userNamespaceRoles),
                auditContext.clientIp(),
                auditContext.userAgent(),
                requestIdAccessor.current(),
                request != null ? request.reason() : null
        );
        pluginIndexService.markDirty();
        return new PluginLifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "YANK",
                yanked.getStatus().name());
    }

    @Transactional
    public PluginLifecycleMutationResponse withdrawReview(String namespace,
                                                          String slug,
                                                          String version,
                                                          String userId,
                                                          AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        PluginVersion withdrawn = pluginGovernanceService.withdrawReview(
                plugin,
                pluginVersion,
                userId,
                auditContext.clientIp(),
                auditContext.userAgent(),
                requestIdAccessor.current()
        );
        pluginIndexService.markDirty();
        return new PluginLifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "WITHDRAW_REVIEW",
                withdrawn.getStatus().name());
    }

    @Transactional
    public PluginLifecycleMutationResponse rereleaseVersion(String namespace,
                                                            String slug,
                                                            String version,
                                                            PluginVersionRereleaseRequest request,
                                                            String userId,
                                                            Map<Long, NamespaceRole> userNamespaceRoles,
                                                            AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        PluginSubmit submission = pluginRereleaseAppService.rerelease(
                plugin,
                pluginVersion,
                request.targetVersion(),
                userId,
                normalizeRoles(userNamespaceRoles),
                auditContext
        );
        return new PluginLifecycleMutationResponse(plugin.getId(), null, "RERELEASE_VERSION",
                submission.getStatus().name());
    }

    @Transactional
    public PluginLifecycleMutationResponse submitForReview(String namespace,
                                                           String slug,
                                                           String version,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNamespaceRoles,
                                                           AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        PluginVersion submitted = pluginGovernanceService.submitForReview(
                plugin,
                pluginVersion,
                userId,
                normalizeRoles(userNamespaceRoles),
                auditContext.clientIp(),
                auditContext.userAgent(),
                requestIdAccessor.current()
        );
        pluginIndexService.markDirty();
        return new PluginLifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "SUBMIT_REVIEW",
                submitted.getStatus().name());
    }

    @Transactional
    public PluginLifecycleMutationResponse confirmPublish(String namespace,
                                                          String slug,
                                                          String version,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNamespaceRoles,
                                                          AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        PluginVersion confirmed = pluginGovernanceService.confirmPublish(
                plugin,
                pluginVersion,
                userId,
                normalizeRoles(userNamespaceRoles),
                auditContext.clientIp(),
                auditContext.userAgent(),
                requestIdAccessor.current()
        );
        pluginIndexService.markDirty();
        return new PluginLifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "CONFIRM_PUBLISH",
                confirmed.getStatus().name());
    }

    @Transactional(readOnly = true)
    public List<PluginGovernableVersion> governableVersions(String namespace,
                                                            String slug,
                                                            String userId,
                                                            Map<Long, NamespaceRole> userNamespaceRoles) {
        Plugin plugin = findPlugin(namespace, slug);
        return pluginGovernanceService.governableVersions(plugin, userId, normalizeRoles(userNamespaceRoles)).stream()
                .map(version -> new PluginGovernableVersion(version.getVersion(), version.getStatus()))
                .toList();
    }

    @Transactional
    public PluginLifecycleMutationResponse hidePlugin(String namespace,
                                                      String slug,
                                                      String reason,
                                                      String userId,
                                                      Set<String> platformRoles,
                                                      AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        pluginGovernanceService.hidePlugin(plugin, userId, platformRoles,
                auditContext.clientIp(), auditContext.userAgent(), requestIdAccessor.current(), reason);
        pluginIndexService.markDirty();
        return new PluginLifecycleMutationResponse(plugin.getId(), null, "HIDE", plugin.getStatus().name());
    }

    @Transactional
    public PluginLifecycleMutationResponse unhidePlugin(String namespace,
                                                        String slug,
                                                        String userId,
                                                        Set<String> platformRoles,
                                                        AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        pluginGovernanceService.unhidePlugin(plugin, userId, platformRoles,
                auditContext.clientIp(), auditContext.userAgent(), requestIdAccessor.current());
        pluginIndexService.markDirty();
        return new PluginLifecycleMutationResponse(plugin.getId(), null, "UNHIDE", plugin.getStatus().name());
    }

    @Transactional
    public PluginLifecycleMutationResponse transferOwner(String namespace,
                                                         String slug,
                                                         String newOwnerId,
                                                         String userId,
                                                         Set<String> platformRoles,
                                                         AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespace, slug);
        pluginGovernanceService.transferOwner(plugin, newOwnerId, userId, platformRoles,
                auditContext.clientIp(), auditContext.userAgent(), requestIdAccessor.current());
        pluginIndexService.markDirty();
        return new PluginLifecycleMutationResponse(plugin.getId(), null, "TRANSFER_OWNER", plugin.getStatus().name());
    }

    private Plugin findPlugin(String namespaceSlug, String pluginSlug) {
        String cleanNamespace = namespaceSlug.startsWith("@") ? namespaceSlug.substring(1) : namespaceSlug;
        Namespace namespace = namespaceRepository.findBySlug(cleanNamespace)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", cleanNamespace));
        return pluginRepository.findLockedByNamespaceIdAndSlug(namespace.getId(), pluginSlug).stream()
                .findFirst()
                .orElseThrow(PluginLifecycleAppService::notFound);
    }

    private PluginVersion findVersion(Long pluginId, String version) {
        return pluginVersionRepository.findByPluginIdAndVersion(pluginId, version)
                .orElseThrow(PluginLifecycleAppService::notFound);
    }

    private Map<Long, NamespaceRole> normalizeRoles(Map<Long, NamespaceRole> userNamespaceRoles) {
        return userNamespaceRoles != null ? userNamespaceRoles : Map.of();
    }

    private static DomainNotFoundException notFound() {
        return new DomainNotFoundException("error.notFound");
    }
}
