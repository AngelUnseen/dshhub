package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.dto.PluginLifecycleMutationResponse;
import com.scb.dshhub.dto.PluginVersionRereleaseRequest;
import com.scb.dshhub.dto.PluginVersionYankRequest;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginLifecycleAppService.PluginGovernableVersion;
import com.scb.dshhub.service.plugin.PluginLifecycleAppService.PluginGovernanceResult;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Workflow-facing application facade for plugin moderation and lifecycle actions.
 *
 * <p>This service provides one explicit application-layer owner for plugin
 * lifecycle mutations and version governance while delegating the detailed
 * behavior to the existing app services.
 */
@Service
public class PluginGovernanceWorkFlowAppService {

    private final PluginLifecycleAppService pluginLifecycleAppService;

    public PluginGovernanceWorkFlowAppService(PluginLifecycleAppService pluginLifecycleAppService) {
        this.pluginLifecycleAppService = pluginLifecycleAppService;
    }

    /**
     * 归档插件
     */
    public PluginGovernanceResult archivePlugin(String namespace,
                                                String slug,
                                                AdminPluginActionRequest request,
                                                String userId,
                                                Map<Long, NamespaceRole> userNsRoles,
                                                AuditRequestContext auditContext) {
        return pluginLifecycleAppService.archivePlugin(namespace, slug, request, userId, userNsRoles, auditContext);
    }

    /**
     * 取消归档插件
     */
    public PluginGovernanceResult unarchivePlugin(String namespace,
                                                  String slug,
                                                  AdminPluginActionRequest request,
                                                  String userId,
                                                  Map<Long, NamespaceRole> userNsRoles,
                                                  AuditRequestContext auditContext) {
        return pluginLifecycleAppService.unarchivePlugin(namespace, slug, request, userId, userNsRoles, auditContext);
    }

    /**
     * 删除版本
     */
    public PluginLifecycleMutationResponse deleteVersion(String namespace,
                                                         String slug,
                                                         String version,
                                                         String userId,
                                                         Map<Long, NamespaceRole> userNsRoles,
                                                         AuditRequestContext auditContext) {
        return pluginLifecycleAppService.deleteVersion(namespace, slug, version, userId, userNsRoles, auditContext);
    }

    public PluginGovernanceResult yankVersion(String namespace,
                                              String slug,
                                              String version,
                                              PluginVersionYankRequest request,
                                              String userId,
                                              Map<Long, NamespaceRole> userNsRoles,
                                              AuditRequestContext auditContext) {
        return pluginLifecycleAppService.yankVersion(namespace, slug, version, request, userId, userNsRoles, auditContext);
    }

    public PluginLifecycleMutationResponse withdrawReview(String namespace,
                                                          String slug,
                                                          String version,
                                                          String userId,
                                                          AuditRequestContext auditContext) {
        return pluginLifecycleAppService.withdrawReview(namespace, slug, version, userId, auditContext);
    }

    public PluginLifecycleMutationResponse rereleaseVersion(String namespace,
                                                            String slug,
                                                            String version,
                                                            PluginVersionRereleaseRequest request,
                                                            String userId,
                                                            Map<Long, NamespaceRole> userNsRoles,
                                                            AuditRequestContext auditContext) {
        return pluginLifecycleAppService.rereleaseVersion(
                namespace, slug, version, request, userId, userNsRoles, auditContext);
    }

    public PluginLifecycleMutationResponse submitForReview(String namespace,
                                                           String slug,
                                                           String version,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNsRoles,
                                                           AuditRequestContext auditContext) {
        return pluginLifecycleAppService.submitForReview(namespace, slug, version, userId, userNsRoles, auditContext);
    }

    public PluginLifecycleMutationResponse confirmPublish(String namespace,
                                                          String slug,
                                                          String version,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNsRoles,
                                                          AuditRequestContext auditContext) {
        return pluginLifecycleAppService.confirmPublish(namespace, slug, version, userId, userNsRoles, auditContext);
    }

    public List<PluginGovernableVersion> governableVersions(String namespace,
                                                            String slug,
                                                            String userId,
                                                            Map<Long, NamespaceRole> userNsRoles) {
        return pluginLifecycleAppService.governableVersions(namespace, slug, userId, userNsRoles);
    }
}
