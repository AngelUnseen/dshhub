package com.scb.dshhub.domain.plugin.service;

import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelDefinitionRepository;
import com.scb.dshhub.domain.label.LabelPermissionChecker;
import com.scb.dshhub.domain.label.LabelSlugValidator;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 插件标签关联的领域服务，写法与 {@link com.scb.dshhub.domain.label.SkillLabelService} 逐层一致：
 * 取资源 → 取词表（slug 归一化 + 大小写不敏感）→ 权限判定 → 幂等写入 / 按关联删除。
 *
 * <p>与技能侧的三处差异都是资源形态决定的，不是实现分歧：
 * <ol>
 *   <li>资源取的是 {@link Plugin}（技能取 {@code Skill}），缺失时报 {@code error.plugin.notFound}；</li>
 *   <li>没有 {@code SkillOwnerAccessPolicy.isReadOnly} 那道降级——插件归属只由 {@code owner_id} 表达；</li>
 *   <li>message key 用 {@code label.plugin.*}（技能侧是 {@code label.skill.*}）。</li>
 * </ol>
 */
@Service
public class PluginLabelService {

    private final int maxLabelsPerPlugin;

    private final PluginRepository pluginRepository;
    private final LabelDefinitionRepository labelDefinitionRepository;
    private final PluginLabelRepository pluginLabelRepository;
    private final LabelPermissionChecker labelPermissionChecker;

    public PluginLabelService(PluginRepository pluginRepository,
                              LabelDefinitionRepository labelDefinitionRepository,
                              PluginLabelRepository pluginLabelRepository,
                              LabelPermissionChecker labelPermissionChecker,
                              @Value("${dshhub.label.max-per-plugin:10}") int maxLabelsPerPlugin) {
        this.pluginRepository = pluginRepository;
        this.labelDefinitionRepository = labelDefinitionRepository;
        this.pluginLabelRepository = pluginLabelRepository;
        this.labelPermissionChecker = labelPermissionChecker;
        this.maxLabelsPerPlugin = requirePositive(maxLabelsPerPlugin, "dshhub.label.max-per-plugin");
    }

    /**
     * 读取插件已挂载的标签关联。
     *
     * <p>与 {@code SkillLabelService#listSkillLabels} 同形：领域服务只负责取关联，可见性与
     * 展示顺序由应用层决定（同一批关联在详情页、标签接口、市场列表里用不同口径投影）。
     *
     * @param pluginId 插件 id
     * @return 关联记录，未挂标签时为空列表
     */
    public List<PluginLabel> listPluginLabels(Long pluginId) {
        return pluginLabelRepository.findByPluginId(pluginId);
    }

    /**
     * 挂载标签，与 {@link com.scb.dshhub.domain.label.SkillLabelService#attachLabel} 同形：
     * 幂等——已挂载时返回既有关系，不重复写库；超过单插件上限时报 400。
     *
     * @param pluginId 插件 id
     * @param labelSlug 标签 slug（大小写不敏感，写库前归一化）
     * @param operatorId 操作人，写入 {@code plugin_label.created_by}
     * @param userNamespaceRoles 操作人的命名空间角色
     * @param platformRoles 平台角色码
     * @return 挂载后的关联（可能是既有关系）
     */
    @Transactional
    public PluginLabel attachLabel(Long pluginId,
                                   String labelSlug,
                                   String operatorId,
                                   Map<Long, NamespaceRole> userNamespaceRoles,
                                   Set<String> platformRoles) {
        Plugin plugin = findPlugin(pluginId);
        LabelDefinition labelDefinition = findLabel(labelSlug);
        requirePluginLabelPermission(plugin, labelDefinition, operatorId, userNamespaceRoles, platformRoles);

        List<PluginLabel> existingLabels = pluginLabelRepository.findByPluginId(pluginId);
        if (existingLabels.size() >= maxLabelsPerPlugin) {
            throw new DomainBadRequestException("label.plugin.too_many", pluginId, maxLabelsPerPlugin);
        }
        return pluginLabelRepository.findByPluginIdAndLabelId(pluginId, labelDefinition.getId())
                .orElseGet(() -> pluginLabelRepository.save(new PluginLabel(pluginId, labelDefinition.getId(), operatorId)));
    }

    /**
     * 摘除标签，与 {@link com.scb.dshhub.domain.label.SkillLabelService#detachLabel} 同形：
     * 未挂载时按"标签关联不存在"报 400，而不是静默成功。
     */
    @Transactional
    public void detachLabel(Long pluginId,
                            String labelSlug,
                            String operatorId,
                            Map<Long, NamespaceRole> userNamespaceRoles,
                            Set<String> platformRoles) {
        Plugin plugin = findPlugin(pluginId);
        LabelDefinition labelDefinition = findLabel(labelSlug);
        requirePluginLabelPermission(plugin, labelDefinition, operatorId, userNamespaceRoles, platformRoles);

        PluginLabel pluginLabel = pluginLabelRepository.findByPluginIdAndLabelId(pluginId, labelDefinition.getId())
                .orElseThrow(() -> new DomainBadRequestException("label.plugin.not_found", pluginId, labelSlug));
        pluginLabelRepository.delete(pluginLabel);
    }

    /**
     * 资源管理权判定，供详情页 {@code canManageLifecycle}（前端据此决定是否显示标签面板，
     * 与技能侧同口径）、可见性端点与扫描摘要复用。
     *
     * <p>身份参数与技能侧 {@code LabelPermissionChecker#canManageSkillLabel} 同形：
     * {@code userId + namespaceId → role + platformRoles}，不再另造调用方投影对象。
     * 不在这里重写规则：与写入口共用 {@link LabelPermissionChecker#canManagePlugin}。
     *
     * @param plugin 插件聚合
     * @param userId 调用方用户 id；{@code null} 表示匿名，一律 {@code false}
     * @param namespaceRoles 调用方的 {@code namespaceId → role} 表；{@code null} 按空表处理
     * @param platformRoles 调用方的平台角色码；{@code null} 按空集合处理
     * @return 可管理本插件标签时为 {@code true}
     */
    public static boolean canManage(Plugin plugin, String userId,
                                    Map<Long, NamespaceRole> namespaceRoles,
                                    Set<String> platformRoles) {
        if (userId == null) {
            return false;
        }
        if (platformRoles != null && platformRoles.contains("SUPER_ADMIN")) {
            return true;
        }
        NamespaceRole role = namespaceRoles == null ? null : namespaceRoles.get(plugin.getNamespaceId());
        return LabelPermissionChecker.canManagePlugin(plugin, userId,
                role == NamespaceRole.ADMIN || role == NamespaceRole.OWNER);
    }

    private Plugin findPlugin(Long pluginId) {
        return pluginRepository.findById(pluginId)
                .orElseThrow(() -> new DomainBadRequestException("error.plugin.notFound", pluginId));
    }

    private LabelDefinition findLabel(String labelSlug) {
        String normalizedSlug = LabelSlugValidator.normalize(labelSlug);
        return labelDefinitionRepository.findBySlugIgnoreCase(normalizedSlug)
                .orElseThrow(() -> new DomainBadRequestException("label.not_found", normalizedSlug));
    }

    private void requirePluginLabelPermission(Plugin plugin,
                                              LabelDefinition labelDefinition,
                                              String operatorId,
                                              Map<Long, NamespaceRole> userNamespaceRoles,
                                              Set<String> platformRoles) {
        if (!labelPermissionChecker.canManagePluginLabel(plugin, labelDefinition, operatorId,
                userNamespaceRoles, platformRoles)) {
            throw new DomainForbiddenException("label.plugin.no_permission");
        }
    }

    private int requirePositive(int value, String propertyName) {
        if (value <= 0) {
            throw new IllegalArgumentException(propertyName + " must be greater than 0");
        }
        return value;
    }
}
