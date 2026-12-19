package com.scb.dshhub.domain.label;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy;
import com.scb.dshhub.domain.skill.SkillOwnerAccessPolicy;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.suite.SkillSuite;
import com.scb.dshhub.domain.suite.SkillSuiteActionContext;
import com.scb.dshhub.domain.suite.SkillSuiteAuthorizationPolicy;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class LabelPermissionChecker {
    private final SkillOwnerAccessPolicy ownerAccess;
    private final PluginOwnerAccessPolicy pluginOwnerAccess;

    public LabelPermissionChecker(SkillOwnerAccessPolicy ownerAccess,
                                  PluginOwnerAccessPolicy pluginOwnerAccess) {
        this.ownerAccess = ownerAccess;
        this.pluginOwnerAccess = pluginOwnerAccess;
    }


    public boolean canManageDefinitions(Set<String> platformRoles) {
        return platformRoles.contains("SUPER_ADMIN");
    }

    public static boolean canManageLabelType(LabelType type, boolean superAdmin) {
        return superAdmin || type != LabelType.PRIVILEGED;
    }

    public boolean canManageSkillLabel(Skill skill,
                                       LabelDefinition labelDefinition,
                                       String userId,
                                       Map<Long, NamespaceRole> userNamespaceRoles,
                                       Set<String> platformRoles) {
        if (platformRoles.contains("SUPER_ADMIN")) {
            return true;
        }
        if (ownerAccess.isReadOnly(skill, userId, platformRoles)) {
            return false;
        }
        if (userId == null) {
            return false;
        }
        if (!canManageLabelType(labelDefinition.getType(), false)) {
            return false;
        }
        NamespaceRole namespaceRole = userNamespaceRoles.get(skill.getNamespaceId());
        return userId.equals(skill.getOwnerId())
                || namespaceRole == NamespaceRole.ADMIN
                || namespaceRole == NamespaceRole.OWNER;
    }

    /**
     * 插件标签的管理权判定，与 {@link #canManageSkillLabel} 同形：
     * 平台 SUPER_ADMIN → 放行；匿名 → 拒绝；标签类型不可管理 → 拒绝；
     * 其余看「是本插件作者」或「是本空间 OWNER / ADMIN」。
     *
     * <p>与技能侧同形，同样有只读降级：TEAM 空间里被移出成员的作者经
     * {@link PluginOwnerAccessPolicy#isReadOnly} 判为只读，标签写权一并回收——读路径（详情下发
     * {@code canManageLifecycle=false}）与写路径（{@code attachLabel} / {@code detachLabel}）
     * 用的是同一条判定，不存在"页面看不到、接口还能改"的缝。
     *
     * @param plugin 插件聚合
     * @param labelDefinition 目标标签定义（用于 PRIVILEGED 类型判定）
     * @param userId 操作人；{@code null} 表示匿名，一律拒绝
     * @param userNamespaceRoles 操作人的命名空间角色
     * @param platformRoles 平台角色码
     */
    public boolean canManagePluginLabel(Plugin plugin,
                                        LabelDefinition labelDefinition,
                                        String userId,
                                        Map<Long, NamespaceRole> userNamespaceRoles,
                                        Set<String> platformRoles) {
        if (platformRoles.contains("SUPER_ADMIN")) {
            return true;
        }
        if (pluginOwnerAccess.isReadOnly(plugin, userId, platformRoles)) {
            return false;
        }
        if (userId == null || !canManageLabelType(labelDefinition.getType(), false)) {
            return false;
        }
        NamespaceRole namespaceRole = userNamespaceRoles.get(plugin.getNamespaceId());
        return canManagePlugin(plugin, userId,
                namespaceRole == NamespaceRole.ADMIN || namespaceRole == NamespaceRole.OWNER);
    }

    /**
     * 插件资源管理权的原子判定：作者本人或空间治理者。
     *
     * <p>刻意只收「已展开的命名空间治理身份」这一个布尔值，让调用方各自决定从哪里取：
     * 写路径与读路径都先拿到 {@code namespaceId → role} 表，再由本方法之外的代码翻成治理身份。
     */
    public static boolean canManagePlugin(Plugin plugin, String userId, boolean namespaceAdmin) {
        return userId != null && (userId.equals(plugin.getOwnerId()) || namespaceAdmin);
    }

    public boolean canManageSuiteLabel(
            SkillSuite suite,
            LabelDefinition labelDefinition,
            String userId,
            Map<Long, NamespaceRole> userNamespaceRoles,
            Set<String> platformRoles
    ) {
        if (platformRoles.contains("SUPER_ADMIN")) {
            return true;
        }
        if (userId == null || !canManageLabelType(labelDefinition.getType(), false)) {
            return false;
        }
        return SkillSuiteAuthorizationPolicy.canCreateVersion(
                suite,
                new SkillSuiteActionContext(
                        userId, userNamespaceRoles, platformRoles, null, null, null));
    }
}
