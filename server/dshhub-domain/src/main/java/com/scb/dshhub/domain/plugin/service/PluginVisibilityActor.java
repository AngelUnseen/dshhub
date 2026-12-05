package com.scb.dshhub.domain.plugin.service;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 可见性判定使用的只读调用方投影。
 *
 * <p>这里不访问仓储：六处调用方必须先解析好成员关系与角色，再调用策略。
 * {@code id} 为 {@code null} 表示匿名，只能看见公开空间里 visibility=PUBLIC 的插件。
 * 成员身份与治理身份刻意分开：普通成员只能看 NAMESPACE_ONLY，
 * PRIVATE 还要看空间的 OWNER / ADMIN，这与技能侧 {@code VisibilityChecker} 的
 * {@code isAdminOrAbove} 口径一致。
 *
 * @param id 稳定用户 id；匿名调用方为 {@code null}
 * @param memberNamespaceIds 调用方所在的命名空间 id 集合
 * @param adminNamespaceIds 调用方担任 OWNER 或 ADMIN 的命名空间 id 集合
 * @param superAdmin 是否持有平台 SUPER_ADMIN 角色（SKILL_ADMIN 不算：技能侧 PRIVATE 口径只认 SUPER_ADMIN）
 */
public record PluginVisibilityActor(String id,
                                    Set<Long> memberNamespaceIds,
                                    Set<Long> adminNamespaceIds,
                                    boolean superAdmin) {

    public PluginVisibilityActor {
        memberNamespaceIds = memberNamespaceIds == null
                ? Collections.emptySet()
                : Collections.unmodifiableSet(new HashSet<>(memberNamespaceIds));
        adminNamespaceIds = adminNamespaceIds == null
                ? Collections.emptySet()
                : Collections.unmodifiableSet(new HashSet<>(adminNamespaceIds));
    }

    public static PluginVisibilityActor anonymous() {
        return new PluginVisibilityActor(null, Set.of(), Set.of(), false);
    }

    /** 兼容便捷重载：不声明空间治理身份。 */
    public static PluginVisibilityActor of(String id, Set<Long> memberNamespaceIds, boolean superAdmin) {
        return of(id, memberNamespaceIds, Set.of(), superAdmin);
    }

    public static PluginVisibilityActor of(String id,
                                           Set<Long> memberNamespaceIds,
                                           Set<Long> adminNamespaceIds,
                                           boolean superAdmin) {
        return new PluginVisibilityActor(Objects.requireNonNull(id, "actor id must not be null"),
                memberNamespaceIds, adminNamespaceIds, superAdmin);
    }

    /**
     * 便捷重载：由 {@code namespaceId → role} 投影一次拆出成员 / 治理身份。
     *
     * <p>控制器侧（{@code PluginActorProjections}）与应用服务侧都从这里构造，
     * 避免"只传成员集合、忘了传治理身份"这类在多角色用户身上才暴露的回归。
     *
     * @param id 稳定用户 id
     * @param namespaceRoles 用户在各命名空间的角色；{@code null} 按空处理
     * @param superAdmin 是否持有平台 SUPER_ADMIN 角色
     */
    public static PluginVisibilityActor of(String id, Map<Long, NamespaceRole> namespaceRoles, boolean superAdmin) {
        Map<Long, NamespaceRole> roles = namespaceRoles == null ? Map.of() : namespaceRoles;
        Set<Long> adminIds = new HashSet<>();
        roles.forEach((namespaceId, role) -> {
            if (role == NamespaceRole.OWNER || role == NamespaceRole.ADMIN) {
                adminIds.add(namespaceId);
            }
        });
        return of(id, new HashSet<>(roles.keySet()), adminIds, superAdmin);
    }

    /** 作者始终能看见自己的插件，即使它位于私有空间。 */
    public boolean isAuthorOf(Plugin plugin) {
        return id != null && id.equals(plugin.getOwnerId());
    }

    /** 调用方是否为该空间的普通成员（NAMESPACE_ONLY 的放行依据）。 */
    public boolean isMemberOf(PluginNamespaceContext namespace) {
        return memberNamespaceIds.contains(namespace.id());
    }

    /** 调用方是否为该空间的 OWNER 或 ADMIN（治理视角，与「是不是普通成员」是两回事）。 */
    public boolean isAdminOf(PluginNamespaceContext namespace) {
        return adminNamespaceIds.contains(namespace.id());
    }
}
