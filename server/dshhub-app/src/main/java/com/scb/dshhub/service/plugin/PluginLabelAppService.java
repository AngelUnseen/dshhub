package com.scb.dshhub.service.plugin;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.service.PluginLabelService;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import com.scb.dshhub.domain.plugin.service.VisibilityDecision;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.MessageResponse;
import com.scb.dshhub.dto.LabelDto;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.LabelDtoProjector;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 插件标签的应用编排，结构与 {@code SkillLabelAppService} 保持一致：
 * 解析资源 → 判定可见性 → 交给领域服务读写 → 用 {@link LabelDtoProjector} 投影。
 */
@Service
public class PluginLabelAppService {
    private final NamespaceRepository namespaceRepository;
    private final PluginRepository pluginRepository;
    private final PluginLabelService pluginLabelService;
    private final LabelDtoProjector labelDtoProjector;
    private final PluginNamespaceContexts namespaceContexts;
    private final RbacService rbacService;
    private final PluginIndexService pluginIndexService;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final Clock clock;

    public PluginLabelAppService(NamespaceRepository namespaceRepository, PluginRepository pluginRepository,
                                 PluginLabelService pluginLabelService, LabelDtoProjector labelDtoProjector,
                                 PluginNamespaceContexts namespaceContexts, RbacService rbacService,
                                 PluginIndexService pluginIndexService, AuditLogService auditLogService,
                                 RequestIdAccessor requestIdAccessor, Clock clock) {
        this.namespaceRepository = namespaceRepository;
        this.pluginRepository = pluginRepository;
        this.pluginLabelService = pluginLabelService;
        this.labelDtoProjector = labelDtoProjector;
        this.namespaceContexts = namespaceContexts;
        this.rbacService = rbacService;
        this.pluginIndexService = pluginIndexService;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.clock = clock;
    }

    /**
     * 列出插件已挂载的分类标签（管理面板的权威读取源）。
     *
     * <p>错误表达与技能 / 套件标签读接口一致：<b>不存在</b>是 400（空间缺失与插件缺失用不同
     * message key），<b>无权</b>是 403。插件详情沿用 404 + {@code error.notFound} 的历史口径，
     * 两套并存属于既定分叉（契约文档尚未记录该偏差，属已知遗留）。
     *
     * <p>返回<b>全部</b>已挂载标签，不按 {@code visible_in_filter} 过滤——那个开关是市场筛选器的
     * 口径；顺序与详情同源（{@link LabelDtoProjector#CATALOG_ORDER}）。
     *
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param userId 调用方 id；{@code null} 表示匿名
     * @param userNsRoles 调用方的命名空间角色
     * @return 按目录口径排序的标签投影
     */
    @Transactional(readOnly = true)
    public List<LabelDto> listPluginLabels(String namespaceSlug, String pluginSlug, String userId,
                                           Map<Long, NamespaceRole> userNsRoles) {
        Plugin plugin = resolvePluginForRead(namespaceSlug, pluginSlug, userId, userNsRoles);
        return labelDtoProjector.project(pluginLabelService.listPluginLabels(plugin.getId()),
                PluginLabel::getLabelId, LabelDtoProjector.CATALOG_ORDER);
    }

    @Transactional
    public LabelDto attachLabel(String namespaceSlug, String pluginSlug, String labelSlug, String userId,
                                Map<Long, NamespaceRole> userNsRoles, AuditRequestContext auditContext) {
        Plugin plugin = lockPublishedPlugin(namespaceSlug, pluginSlug);
        PluginLabel attached = pluginLabelService.attachLabel(plugin, labelSlug, actor(userId, userNsRoles));
        afterChange(plugin, "PLUGIN_LABEL_ATTACH", userId, auditContext, labelSlug);
        return labelDtoProjector.project(List.of(attached), PluginLabel::getLabelId,
                LabelDtoProjector.CATALOG_ORDER).getFirst();
    }

    @Transactional
    public MessageResponse detachLabel(String namespaceSlug, String pluginSlug, String labelSlug, String userId,
                                       Map<Long, NamespaceRole> userNsRoles, AuditRequestContext auditContext) {
        Plugin plugin = lockPublishedPlugin(namespaceSlug, pluginSlug);
        pluginLabelService.detachLabel(plugin, labelSlug, actor(userId, userNsRoles));
        afterChange(plugin, "PLUGIN_LABEL_DETACH", userId, auditContext, labelSlug);
        return new MessageResponse("Label detached");
    }

    /**
     * 写路径的插件解析：锁行以串行化并发编辑（读路径不加锁，见 {@link #resolvePluginForRead}）。
     */
    private Plugin lockPublishedPlugin(String namespaceSlug, String pluginSlug) {
        return namespaceRepository.findBySlug(namespaceSlug).map(Namespace::getId)
                .flatMap(id -> pluginRepository
                        .findLockedPublishedByNamespaceIdAndSlug(id, pluginSlug).stream().findFirst())
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
    }

    /** 变更后的固定副作用：刷新插件时间戳、标记索引重建、写审计。 */
    private void afterChange(Plugin plugin, String action, String userId,
                             AuditRequestContext auditContext, String labelSlug) {
        plugin.touch(clock.instant());
        pluginIndexService.markDirty();
        recordAudit(action, userId, plugin.getId(), auditContext, labelSlug);
    }

    /**
     * 读路径的可见性判定：与 {@code SkillLabelAppService#resolveSkillForRead} 同形——
     * 先解析资源（不存在即 400），SUPER_ADMIN 直接放行，其余交给 {@link PluginVisibilityPolicy}。
     */
    private Plugin resolvePluginForRead(String namespaceSlug, String pluginSlug, String userId,
                                        Map<Long, NamespaceRole> userNsRoles) {
        Namespace namespace = namespaceRepository.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", namespaceSlug));
        Plugin plugin = publishedPlugin(namespace.getId(), pluginSlug);
        Set<String> platformRoles = platformRoles(userId);
        if (platformRoles.contains("SUPER_ADMIN")) {
            return plugin;
        }
        VisibilityDecision decision = PluginVisibilityPolicy.evaluate(plugin,
                namespaceContexts.contextOf(namespace), actor(userId, userNsRoles, platformRoles));
        if (!decision.canView()) {
            throw new DomainForbiddenException("error.forbidden");
        }
        return plugin;
    }

    /**
     * 已上架插件的唯一解析口径：同 slug 多条时取第一条 {@link Plugin#isPublished()} 的，
     * 都没有即"不存在"（未上架、归档、隐藏与从不存在的区别由可见性策略体现）。
     */
    private Plugin publishedPlugin(Long namespaceId, String pluginSlug) {
        return pluginRepository.findByNamespaceIdAndSlug(namespaceId, pluginSlug).stream()
                .filter(Plugin::isPublished)
                .findFirst()
                .orElseThrow(() -> new DomainBadRequestException("error.plugin.notFound", pluginSlug));
    }

    private PluginVisibilityActor actor(String userId, Map<Long, NamespaceRole> userNsRoles) {
        return actor(userId, userNsRoles, platformRoles(userId));
    }

    private PluginVisibilityActor actor(String userId, Map<Long, NamespaceRole> userNsRoles,
                                        Set<String> platformRoles) {
        return userId == null
                ? PluginVisibilityActor.anonymous()
                : PluginVisibilityActor.of(userId, normalizeRoles(userNsRoles),
                        platformRoles.contains("SUPER_ADMIN"));
    }

    private Map<Long, NamespaceRole> normalizeRoles(Map<Long, NamespaceRole> userNsRoles) {
        return userNsRoles != null ? userNsRoles : Map.of();
    }

    private Set<String> platformRoles(String userId) {
        return userId == null ? Set.of() : rbacService.getUserRoleCodes(userId);
    }

    private void recordAudit(String action, String userId, Long targetId,
                             AuditRequestContext auditContext, String labelSlug) {
        auditLogService.record(userId, action, "PLUGIN", targetId, requestIdAccessor.current(),
                auditContext != null ? auditContext.clientIp() : null,
                auditContext != null ? auditContext.userAgent() : null,
                AuditDetail.of("labelSlug", labelSlug));
    }
}
