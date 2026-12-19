package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.dto.LifecycleMutationResponse;
import com.scb.dshhub.dto.PluginVersionRereleaseRequest;
import com.scb.dshhub.service.AuditRequestContext;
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
     * 插件归档
     */
    public LifecycleMutationResponse archivePlugin(String namespace,
                                                        String slug,
                                                        AdminPluginActionRequest request,
                                                        String userId,
                                                        Map<Long, NamespaceRole> userNsRoles,
                                                        AuditRequestContext auditContext) {
        return pluginLifecycleAppService.archivePlugin(namespace, slug, request, userId, userNsRoles, auditContext);
    }

    /**
     * 取消插件归档
     */
    public LifecycleMutationResponse unarchivePlugin(String namespace,
                                                          String slug,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNsRoles,
                                                          AuditRequestContext auditContext) {
        return pluginLifecycleAppService.unarchivePlugin(namespace, slug, userId, userNsRoles, auditContext);
    }

    /**
     * 删除插件版本
     */
    public LifecycleMutationResponse deleteVersion(String namespace,
                                                         String slug,
                                                         String version,
                                                         String userId,
                                                         Map<Long, NamespaceRole> userNsRoles,
                                                         AuditRequestContext auditContext) {
        return pluginLifecycleAppService.deleteVersion(namespace, slug, version, userId, userNsRoles, auditContext);
    }

    /**
     * 撤回插件版本
     */
    public LifecycleMutationResponse yankVersion(String namespace,
                                                       String slug,
                                                       String version,
                                                       AdminPluginActionRequest request,
                                                       String userId,
                                                       Map<Long, NamespaceRole> userNsRoles,
                                                       AuditRequestContext auditContext) {
        return pluginLifecycleAppService.yankVersion(namespace, slug, version, request, userId, userNsRoles, auditContext);
    }

    /**
     * 撤回审核申请
     */
    public LifecycleMutationResponse withdrawReview(String namespace,
                                                          String slug,
                                                          String version,
                                                          String userId,
                                                          AuditRequestContext auditContext) {
        return pluginLifecycleAppService.withdrawReview(namespace, slug, version, userId, auditContext);
    }

    /**
     * 重新发布版本
     */
    public LifecycleMutationResponse rereleaseVersion(String namespace,
                                                            String slug,
                                                            String version,
                                                            PluginVersionRereleaseRequest request,
                                                            String userId,
                                                            Map<Long, NamespaceRole> userNsRoles,
                                                            AuditRequestContext auditContext) {
        return pluginLifecycleAppService.rereleaseVersion(
                namespace, slug, version, request, userId, userNsRoles, auditContext);
    }

    /**
     * 提交版本审核
     */
    public LifecycleMutationResponse submitForReview(String namespace,
                                                           String slug,
                                                           String version,
                                                           String targetVisibility,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNsRoles,
                                                           java.util.Set<String> platformRoles,
                                                           AuditRequestContext auditContext) {
        return pluginLifecycleAppService.submitForReview(namespace, slug, version, targetVisibility, userId,
                userNsRoles, platformRoles, auditContext);
    }

    /**
     * 确认版本发布
     */
    public LifecycleMutationResponse confirmPublish(String namespace,
                                                          String slug,
                                                          String version,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNsRoles,
                                                          java.util.Set<String> platformRoles,
                                                          java.util.Set<String> tokenCapabilities,
                                                          AuditRequestContext auditContext) {
        return pluginLifecycleAppService.confirmPublish(namespace, slug, version, userId, userNsRoles,
                platformRoles, tokenCapabilities, auditContext);
    }

}
