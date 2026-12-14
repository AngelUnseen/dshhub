package com.scb.dshhub.service.plugin;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.*;
import com.scb.dshhub.domain.plugin.service.PluginLabelService;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.dto.MessageResponse;
import com.scb.dshhub.dto.LabelDto;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.LabelDtoProjector;
import com.scb.dshhub.util.TransactionUtil;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 插件标签的应用编排，方法形状与 {@code SkillLabelAppService} 逐一对应：
 * 解析资源 → 判定可见性（仅读路径）→ 交给领域服务读写 → 用 {@link LabelDtoProjector} 投影
 * → 派发异步副作用（{@link TransactionUtil#afterCommit}）→ 写审计。
 *
 * <p>与技能侧没有排序差异：两侧都交给 {@link LabelDtoProjector}，口径统一为
 * {@link LabelDtoProjector#TYPE_SLUG_ORDER}（type 名称 + slug）。插件详情与市场列表走的
 * {@code PluginLabelQueryRepository} 也是同一口径，因此"详情页顺序和标签接口顺序不一样"
 * 不会出现。{@code sort_order} 只用于标签目录自身的展示与索引主标签，不参与这里的排序。
 *
 * <p>副作用机制与技能侧完全一致：都是提交后派发异步任务，异步线程不能早于提交读到新数据。
 * 只是被派发的东西不同——技能侧重建设单个技能的搜索文档，插件侧标记索引需要重建
 * （{@link PluginIndexSyncService}）。
 *
 * <p><b>刻意不做</b>：挂摘标签不 {@code touch} 插件行。标签不是插件版本的一部分，
 * 技能侧的标签变更同样不动 {@code skill.updated_at}；插件的 {@code updated_at} 只表达
 * 版本 / 可见性 / 归档这类"插件本身"的变更（它同时是「我的插件」列表的排序键）。
 * 挂摘痕迹在审计表里，不靠这一列承载。
 */
@Service
public class PluginLabelAppService {

    private final NamespaceRepository namespaceRepository;
    private final PluginRepository pluginRepository;
    private final PluginLabelService pluginLabelService;
    private final LabelDtoProjector labelDtoProjector;
    private final PluginVisibilityChecker pluginVisibilityChecker;
    private final RbacService rbacService;
    private final PluginIndexSyncService pluginIndexSyncService;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;

    public PluginLabelAppService(NamespaceRepository namespaceRepository,
                                 PluginRepository pluginRepository,
                                 PluginLabelService pluginLabelService,
                                 LabelDtoProjector labelDtoProjector,
                                 PluginVisibilityChecker pluginVisibilityChecker,
                                 RbacService rbacService,
                                 PluginIndexSyncService pluginIndexSyncService,
                                 AuditLogService auditLogService,
                                 RequestIdAccessor requestIdAccessor) {
        this.namespaceRepository = namespaceRepository;
        this.pluginRepository = pluginRepository;
        this.pluginLabelService = pluginLabelService;
        this.labelDtoProjector = labelDtoProjector;
        this.pluginVisibilityChecker = pluginVisibilityChecker;
        this.rbacService = rbacService;
        this.pluginIndexSyncService = pluginIndexSyncService;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
    }

    /**
     * 列出插件已挂载的标签
     *
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param userId 调用方 id；{@code null} 表示匿名
     * @param userNsRoles 调用方的命名空间角色
     * @return 标签列表
     */
    @Transactional(readOnly = true)
    public List<LabelDto> listPluginLabels(String namespaceSlug,
                                           String pluginSlug,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles) {
        Plugin plugin = resolvePluginForRead(namespaceSlug, pluginSlug, userId, userNsRoles, platformRoles(userId));
        return toDtos(pluginLabelService.listPluginLabels(plugin.getId()));
    }

    /**
     * 按插件 id 列出已挂载的标签，不做可见性判定。
     *
     * <p>与 {@code SkillLabelAppService#listSkillLabelsBySkillId} 同形：调用方已经解析过资源
     * 并做过可见性裁决（详情页就是这种情形），再解析一遍既多两次查询，也让"详情页可见、
     * 标签接口 403"这类口径漂移有了发生的空间。
     *
     * @param pluginId 插件 id
     * @return 标签列表；口径与 {@link #listPluginLabels} 完全一致
     */
    public List<LabelDto> listPluginLabelsByPluginId(Long pluginId) {
        return toDtos(pluginLabelService.listPluginLabels(pluginId));
    }

    /**
     * 添加插件标签
     */
    @Transactional
    public LabelDto attachLabel(String namespaceSlug,
                                String pluginSlug,
                                String labelSlug,
                                String userId,
                                Map<Long, NamespaceRole> userNsRoles,
                                AuditRequestContext auditContext) {
        Plugin plugin = resolvePlugin(namespaceSlug, pluginSlug);
        PluginLabel attached = pluginLabelService.attachLabel(
                plugin.getId(),
                labelSlug,
                userId,
                normalizeRoles(userNsRoles),
                platformRoles(userId)
        );
        TransactionUtil.afterCommit(pluginIndexSyncService::rebuildPlugin);
        recordAudit(AuditAction.PLUGIN_LABEL_ATTACH, userId, plugin.getId(), auditContext, AuditDetail.of("labelSlug", labelSlug));
        return toDtos(List.of(attached)).getFirst();
    }

    /**
     * 移除插件标签
     */
    @Transactional
    public MessageResponse detachLabel(String namespaceSlug,
                                       String pluginSlug,
                                       String labelSlug,
                                       String userId,
                                       Map<Long, NamespaceRole> userNsRoles,
                                       AuditRequestContext auditContext) {
        Plugin plugin = resolvePlugin(namespaceSlug, pluginSlug);
        pluginLabelService.detachLabel(
                plugin.getId(),
                labelSlug,
                userId,
                normalizeRoles(userNsRoles),
                platformRoles(userId)
        );
        TransactionUtil.afterCommit(pluginIndexSyncService::rebuildPlugin);
        recordAudit(AuditAction.PLUGIN_LABEL_DETACH, userId, plugin.getId(), auditContext, AuditDetail.of("labelSlug", labelSlug));
        return new MessageResponse("Label detached");
    }

    private List<LabelDto> toDtos(List<PluginLabel> pluginLabels) {
        return labelDtoProjector.project(pluginLabels, PluginLabel::getLabelId);
    }

    /**
     * 写时解析获取插件
     */
    private Plugin resolvePlugin(String namespaceSlug, String pluginSlug) {
        Namespace namespace = requireNamespace(namespaceSlug);
        return pluginRepository.findByNamespaceIdAndSlug(namespace.getId(), pluginSlug)
                .orElseThrow(() -> new DomainBadRequestException("error.plugin.notFound", pluginSlug));
    }

    /**
     * 读时解析获取插件
     */
    private Plugin resolvePluginForRead(String namespaceSlug,
                                        String pluginSlug,
                                        String userId,
                                        Map<Long, NamespaceRole> userNsRoles,
                                        Set<String> platformRoles) {
        Plugin plugin = resolvePlugin(namespaceSlug, pluginSlug);
        if (platformRoles.contains("SUPER_ADMIN")) {
            return plugin;
        }
        if (!pluginVisibilityChecker.canAccess(plugin, userId, normalizeRoles(userNsRoles), platformRoles)) {
            throw new DomainForbiddenException("error.plugin.access.denied", pluginSlug);
        }
        return plugin;
    }

    private Namespace requireNamespace(String namespaceSlug) {
        return namespaceRepository.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", namespaceSlug));
    }

    private Map<Long, NamespaceRole> normalizeRoles(Map<Long, NamespaceRole> userNsRoles) {
        return userNsRoles != null ? userNsRoles : Map.of();
    }

    private Set<String> platformRoles(String userId) {
        return userId == null ? Set.of() : rbacService.getUserRoleCodes(userId);
    }

    private void recordAudit(AuditAction action,
                             String userId,
                             Long targetId,
                             AuditRequestContext auditContext,
                             String detailJson) {
        auditLogService.record(
                userId,
                action,
                "PLUGIN",
                targetId,
                requestIdAccessor.current(),
                auditContext != null ? auditContext.clientIp() : null,
                auditContext != null ? auditContext.userAgent() : null,
                detailJson
        );
    }
}
