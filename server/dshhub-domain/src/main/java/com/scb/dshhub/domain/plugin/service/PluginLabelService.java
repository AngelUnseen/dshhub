package com.scb.dshhub.domain.plugin.service;

import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelDefinitionRepository;
import com.scb.dshhub.domain.label.LabelPermissionChecker;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

@Service
public class PluginLabelService {
    private final PluginLabelRepository pluginLabelRepository;
    private final LabelDefinitionRepository definitions;

    public PluginLabelService(PluginLabelRepository pluginLabelRepository, LabelDefinitionRepository definitions) {
        this.pluginLabelRepository = pluginLabelRepository;
        this.definitions = definitions;
    }

    public static boolean canManage(Plugin plugin, PluginVisibilityActor actor) {
        return actor != null && actor.id() != null && (actor.superAdmin()
                || actor.isAuthorOf(plugin) || actor.adminNamespaceIds().contains(plugin.getNamespaceId()));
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
     * 幂等——已挂载时返回既有关系，不重复写库。
     *
     * <p>调用方需先锁插件行以串行化并发编辑（见 {@code PluginLabelAppService}）。
     *
     * @return 挂载后的关联（可能是既有关系）
     */
    public PluginLabel attachLabel(Plugin plugin, String slug, PluginVisibilityActor actor) {
        LabelDefinition definition = requireManageableLabel(plugin, slug, actor);
        return pluginLabelRepository.findByPluginId(plugin.getId()).stream()
                .filter(link -> Objects.equals(link.getLabelId(), definition.getId()))
                .findFirst()
                .orElseGet(() -> pluginLabelRepository.save(new PluginLabel(plugin.getId(), definition.getId(), actor.id())));
    }

    /**
     * 摘除标签，与 {@link com.scb.dshhub.domain.label.SkillLabelService#detachLabel} 同形：
     * 未挂载时按"标签关联不存在"报错，而不是静默成功。
     */
    public void detachLabel(Plugin plugin, String slug, PluginVisibilityActor actor) {
        LabelDefinition definition = requireManageableLabel(plugin, slug, actor);
        boolean attached = pluginLabelRepository.findByPluginId(plugin.getId()).stream()
                .anyMatch(link -> Objects.equals(link.getLabelId(), definition.getId()));
        if (!attached) {
            throw new DomainNotFoundException("label.not_found", slug);
        }
        pluginLabelRepository.delete(plugin.getId(), definition.getId());
    }

    /** 写入口共用的前置校验：资源管理权 → 词表存在 → 标签类型管理权。 */
    private LabelDefinition requireManageableLabel(Plugin plugin, String slug, PluginVisibilityActor actor) {
        if (!canManage(plugin, actor)) {
            throw new DomainForbiddenException("error.forbidden");
        }
        LabelDefinition definition = definitions.findBySlug(slug)
                .orElseThrow(() -> new DomainNotFoundException("label.not_found", slug));
        if (!LabelPermissionChecker.canManageLabelType(definition.getType(), actor.superAdmin())) {
            throw new DomainForbiddenException("error.forbidden");
        }
        return definition;
    }
}
