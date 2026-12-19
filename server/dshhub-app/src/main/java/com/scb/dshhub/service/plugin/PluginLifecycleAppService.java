package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.dto.LifecycleMutationResponse;
import com.scb.dshhub.dto.PluginVersionRereleaseRequest;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.util.Map;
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

    @Transactional
    public LifecycleMutationResponse archivePlugin(String namespaceSlug,
                                                         String pluginSlug,
                                                         AdminPluginActionRequest request,
                                                         String userId,
                                                         Map<Long, NamespaceRole> userNamespaceRoles,
                                                         AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespaceSlug, pluginSlug);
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
            pluginIndexService.rebuild();
        }
        return new LifecycleMutationResponse(archived.getId(), null, "ARCHIVE", archived.getStatus().name());
    }

    @Transactional
    public LifecycleMutationResponse unarchivePlugin(String namespaceSlug,
                                                           String pluginSlug,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNamespaceRoles,
                                                           AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespaceSlug, pluginSlug);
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
            pluginIndexService.rebuild();
        }
        return new LifecycleMutationResponse(restored.getId(), null, "UNARCHIVE", restored.getStatus().name());
    }

    @Transactional
    public LifecycleMutationResponse deleteVersion(String namespaceSlug,
                                                         String pluginSlug,
                                                         String version,
                                                         String userId,
                                                         Map<Long, NamespaceRole> userNamespaceRoles,
                                                         AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespaceSlug, pluginSlug);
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
        pluginIndexService.rebuild();
        return new LifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "DELETE_VERSION", version);
    }

    @Transactional
    public LifecycleMutationResponse yankVersion(String namespaceSlug,
                                                       String pluginSlug,
                                                       String version,
                                                       AdminPluginActionRequest request,
                                                       String userId,
                                                       Map<Long, NamespaceRole> userNamespaceRoles,
                                                       AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespaceSlug, pluginSlug);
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
        pluginIndexService.rebuild();
        return new LifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "YANK",
                yanked.getStatus().name());
    }

    @Transactional
    public LifecycleMutationResponse withdrawReview(String namespaceSlug,
                                                          String pluginSlug,
                                                          String version,
                                                          String userId,
                                                          AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespaceSlug, pluginSlug);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        PluginVersion withdrawn = pluginGovernanceService.withdrawReview(
                plugin,
                pluginVersion,
                userId,
                auditContext.clientIp(),
                auditContext.userAgent(),
                requestIdAccessor.current()
        );
        pluginIndexService.rebuild();
        return new LifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "WITHDRAW_REVIEW",
                withdrawn.getStatus().name());
    }

    @Transactional
    public LifecycleMutationResponse rereleaseVersion(String namespaceSlug,
                                                            String pluginSlug,
                                                            String version,
                                                            PluginVersionRereleaseRequest request,
                                                            String userId,
                                                            Map<Long, NamespaceRole> userNamespaceRoles,
                                                            AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespaceSlug, pluginSlug);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        PluginVersion rereleased = pluginRereleaseAppService.rerelease(
                plugin,
                pluginVersion,
                request.targetVersion(),
                userId,
                normalizeRoles(userNamespaceRoles),
                request.confirmWarnings(),
                auditContext
        );
        return new LifecycleMutationResponse(plugin.getId(), rereleased.getId(), "RERELEASE_VERSION",
                rereleased.getStatus().name());
    }

    @Transactional
    public LifecycleMutationResponse submitForReview(String namespaceSlug,
                                                           String pluginSlug,
                                                           String version,
                                                           String targetVisibility,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNamespaceRoles,
                                                           java.util.Set<String> platformRoles,
                                                           AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespaceSlug, pluginSlug);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        PluginVersion submitted = pluginGovernanceService.submitForReview(
                plugin,
                pluginVersion,
                requireTargetVisibility(targetVisibility),
                userId,
                normalizeRoles(userNamespaceRoles),
                platformRoles == null ? java.util.Set.of() : platformRoles,
                auditContext.clientIp(),
                auditContext.userAgent(),
                requestIdAccessor.current()
        );
        pluginIndexService.rebuild();
        return new LifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "SUBMIT_REVIEW",
                submitted.getStatus().name());
    }

    @Transactional
    public LifecycleMutationResponse confirmPublish(String namespaceSlug,
                                                          String pluginSlug,
                                                          String version,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNamespaceRoles,
                                                          java.util.Set<String> platformRoles,
                                                          java.util.Set<String> tokenCapabilities,
                                                          AuditRequestContext auditContext) {
        Plugin plugin = findPlugin(namespaceSlug, pluginSlug);
        PluginVersion pluginVersion = findVersion(plugin.getId(), version);
        PluginVersion confirmed = pluginGovernanceService.confirmPublish(
                plugin,
                pluginVersion,
                userId,
                normalizeRoles(userNamespaceRoles),
                platformRoles == null ? java.util.Set.of() : platformRoles,
                tokenCapabilities,
                auditContext.clientIp(),
                auditContext.userAgent(),
                requestIdAccessor.current()
        );
        pluginIndexService.rebuild();
        return new LifecycleMutationResponse(plugin.getId(), pluginVersion.getId(), "CONFIRM_PUBLISH",
                confirmed.getStatus().name());
    }

    /** 与技能侧 {@code SkillVisibility.valueOf(targetVisibility)} 同一条解析；非法值一律 400。 */
    private PluginVisibility requireTargetVisibility(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new DomainBadRequestException("plugin.error.visibilityInvalid");
        }
        for (PluginVisibility candidate : PluginVisibility.values()) {
            if (candidate == PluginVisibility.PRIVATE) {
                continue;
            }
            if (candidate.name().equalsIgnoreCase(raw.trim())) {
                return candidate;
            }
        }
        throw new DomainBadRequestException("plugin.error.visibilityInvalid");
    }

    /**
     * 隐藏插件：写 hidden 三列与 updatedBy，不动容器状态与 latest 指针。
     *
     * <p>返回聚合本身、由控制器组装响应，与技能侧
     * {@code AdminSkillController} 的分工一致。
     */
    @Transactional
    public Plugin hidePlugin(Long pluginId, String reason, String userId, AuditRequestContext auditContext) {
        Plugin plugin = findById(pluginId);
        pluginGovernanceService.hidePlugin(plugin, userId,
                auditContext.clientIp(), auditContext.userAgent(), requestIdAccessor.current(), reason);
        pluginIndexService.rebuild();
        return plugin;
    }

    /**
     * 恢复上架：只清隐藏标记，不重算 latest 指针、不重校验扫描裁决。
     */
    @Transactional
    public Plugin unhidePlugin(Long pluginId, String userId, AuditRequestContext auditContext) {
        Plugin plugin = findById(pluginId);
        pluginGovernanceService.unhidePlugin(plugin, userId,
                auditContext.clientIp(), auditContext.userAgent(), requestIdAccessor.current());
        pluginIndexService.rebuild();
        return plugin;
    }

    /**
     * 撤版（平台治理）：按版本 ID 寻址，与技能侧
     * {@code AdminSkillController.yankVersion} 同构；快照随之失效，需重建索引。
     */
    @Transactional
    public PluginVersion yankVersionById(Long versionId, String reason, String userId, AuditRequestContext auditContext) {
        PluginVersion yanked = pluginGovernanceService.yankVersionAsAdmin(
                versionId,
                userId,
                auditContext.clientIp(),
                auditContext.userAgent(),
                requestIdAccessor.current(),
                reason
        );
        pluginIndexService.rebuild();
        return yanked;
    }

    private Plugin findById(Long pluginId) {
        return pluginRepository.findById(pluginId)
                .orElseThrow(() -> new DomainNotFoundException("error.plugin.notFound", pluginId));
    }

    private Plugin findPlugin(String namespaceSlug, String pluginSlug) {
        String cleanNamespace = namespaceSlug.startsWith("@") ? namespaceSlug.substring(1) : namespaceSlug;
        Namespace namespace = namespaceRepository.findBySlug(cleanNamespace)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", cleanNamespace));
        return pluginRepository.findByNamespaceIdAndSlug(namespace.getId(), pluginSlug)
                .orElseThrow(() ->  new DomainNotFoundException("error.plugin.notFound", cleanNamespace));
    }

    private PluginVersion findVersion(Long pluginId, String version) {
        return pluginVersionRepository.findByPluginIdAndVersion(pluginId, version)
                .orElseThrow(() ->  new DomainNotFoundException("error.plugin.version.notFound", version));
    }

    private Map<Long, NamespaceRole> normalizeRoles(Map<Long, NamespaceRole> userNamespaceRoles) {
        return userNamespaceRoles != null ? userNamespaceRoles : Map.of();
    }

}
