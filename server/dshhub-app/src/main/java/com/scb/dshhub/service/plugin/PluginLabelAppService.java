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
 * <p>与技能侧保留的差异只有两条，都已确认是既定口径：
 * <ol>
 *   <li>排序用 {@link LabelDtoProjector#CATALOG_ORDER}（{@code sort_order, id}），技能侧用
 *       {@link LabelDtoProjector#TYPE_SLUG_ORDER}；</li>
 *   <li>读路径的 403 message key 用 {@code error.forbidden}，技能侧用 {@code error.skill.access.denied}。</li>
 * </ol>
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
    private final PluginNamespaceContexts namespaceContexts;
    private final RbacService rbacService;
    private final PluginIndexSyncService pluginIndexSyncService;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;

    public PluginLabelAppService(NamespaceRepository namespaceRepository,
                                 PluginRepository pluginRepository,
                                 PluginLabelService pluginLabelService,
                                 LabelDtoProjector labelDtoProjector,
                                 PluginNamespaceContexts namespaceContexts,
                                 RbacService rbacService,
                                 PluginIndexSyncService pluginIndexSyncService,
                                 AuditLogService auditLogService,
                                 RequestIdAccessor requestIdAccessor) {
        this.namespaceRepository = namespaceRepository;
        this.pluginRepository = pluginRepository;
        this.pluginLabelService = pluginLabelService;
        this.labelDtoProjector = labelDtoProjector;
        this.namespaceContexts = namespaceContexts;
        this.rbacService = rbacService;
        this.pluginIndexSyncService = pluginIndexSyncService;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
    }

    /**
     * 列出插件已挂载的分类标签（详情页标签面板的权威读取源）。
     *
     * <p>能读的条件与详情页逐条一致：已上架插件按可见性放行（不通过 403），
     * 未上架插件只有作者本人能读（其他人按"不存在"返回 400）——草稿详情页上的标签面板
     * 要能在同一套解析下拿到数据，否则作者能看见页面、却读不到自己的标签。
     *
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param userId 调用方 id；{@code null} 表示匿名
     * @param userNsRoles 调用方的命名空间角色
     * @return 按目录口径排序的标签投影
     */
    @Transactional(readOnly = true)
    public List<LabelDto> listPluginLabels(String namespaceSlug,
                                           String pluginSlug,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles) {
        Plugin plugin = resolvePluginForRead(namespaceSlug, pluginSlug, userId, userNsRoles, platformRoles(userId));
        return toDtos(pluginLabelService.listPluginLabels(plugin.getId()));
    }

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
        TransactionUtil.afterCommit(() -> pluginIndexSyncService.rebuildPlugin());
        recordAudit("PLUGIN_LABEL_ATTACH", userId, plugin.getId(), auditContext, AuditDetail.of("labelSlug", labelSlug));
        return toDtos(List.of(attached)).getFirst();
    }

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
        TransactionUtil.afterCommit(() -> pluginIndexSyncService.rebuildPlugin());
        recordAudit("PLUGIN_LABEL_DETACH", userId, plugin.getId(), auditContext, AuditDetail.of("labelSlug", labelSlug));
        return new MessageResponse("Label detached");
    }

    private List<LabelDto> toDtos(List<PluginLabel> pluginLabels) {
        return labelDtoProjector.project(pluginLabels, PluginLabel::getLabelId,
                LabelDtoProjector.CATALOG_ORDER);
    }

    /**
     * 写路径的资源解析，与 {@code SkillLabelAppService#resolveSkill} 同形：
     * 空间缺失 → 400 {@code error.namespace.slug.notFound}，插件缺失 → 400 {@code error.plugin.notFound}。
     *
     * <p>不加行锁、不要求已上架，与技能侧一致：并发重复挂载由 {@code uq_plugin_label} 唯一键兜底，
     * 挂摘未上架 / 已归档插件不会破坏任何读口径（索引生成本来就会过滤它们）。
     */
    private Plugin resolvePlugin(String namespaceSlug, String pluginSlug) {
        Namespace namespace = requireNamespace(namespaceSlug);
        return pluginRepository.findByNamespaceIdAndSlug(namespace.getId(), pluginSlug).stream()
                .findFirst()
                .orElseThrow(() -> new DomainBadRequestException("error.plugin.notFound", pluginSlug));
    }

    /**
     * 读路径的可见性判定，与 {@code SkillLabelAppService#resolveSkillForRead} 同形——
     * 先解析资源（不存在即 400），SUPER_ADMIN 直接放行，其余交给可见性判定。
     *
     * <p>未上架插件单列一条：<b>只有作者本人可读</b>，与详情页 {@code OWNER_PREVIEW} 同口径——
     * 作者能在草稿详情页上看到标签面板，就得能从同一个页面读到标签；其他人仍按"不存在"处理，
     * 不因"作者有权限"而暴露这一行的存在性。
     */
    private Plugin resolvePluginForRead(String namespaceSlug,
                                        String pluginSlug,
                                        String userId,
                                        Map<Long, NamespaceRole> userNsRoles,
                                        Set<String> platformRoles) {
        Namespace namespace = requireNamespace(namespaceSlug);
        Plugin plugin = resolvePlugin(namespaceSlug, pluginSlug);
        if (platformRoles.contains("SUPER_ADMIN")) {
            return plugin;
        }
        if (!plugin.isPublished()) {
            if (userId != null && userId.equals(plugin.getOwnerId())) {
                return plugin;
            }
            throw new DomainBadRequestException("error.plugin.notFound", pluginSlug);
        }
        VisibilityDecision decision = PluginVisibilityPolicy.evaluate(plugin,
                namespaceContexts.contextOf(namespace), actor(userId, userNsRoles, platformRoles));
        if (!decision.canView()) {
            throw new DomainForbiddenException("error.forbidden");
        }
        return plugin;
    }

    private Namespace requireNamespace(String namespaceSlug) {
        return namespaceRepository.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", namespaceSlug));
    }

    /**
     * 同 slug 的唯一解析口径：{@code uq_plugin_namespace_slug} 保证至多一行，读写路径共用。
     *
     * <p>不含任何"是否已上架"的判断——写路径要能挂摘未上架插件，读路径的过滤在调用方各自表达。
     */
    private Plugin pluginBySlug(Long namespaceId, String pluginSlug) {
        return pluginRepository.findByNamespaceIdAndSlug(namespaceId, pluginSlug).stream()
                .findFirst()
                .orElseThrow(() -> new DomainBadRequestException("error.plugin.notFound", pluginSlug));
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

    private void recordAudit(String action,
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
