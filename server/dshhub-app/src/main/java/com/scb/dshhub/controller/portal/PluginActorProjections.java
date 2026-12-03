package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 插件侧控制器共用的"调用方投影"解析（详情 / 扫描摘要 / 我的插件）。
 *
 * <p>为什么抽出来：这三处都从同一个 {@code PlatformPrincipal} 与同一份
 * {@code userNsRoles} 请求属性出发，但需要三种形状（可见性调用方、成员 id 集合、平台角色）。
 * 一旦各控制器各写一遍，最容易出现的回归是<b>只传成员集合、忘了传治理身份</b>——
 * 表现是"空间 ADMIN 打开 NAMESPACE_ONLY 插件被判 403"，而这种错在单测里很难被察觉，
 * 因为它只在多角色用户身上出现。
 */
final class PluginActorProjections {

    private PluginActorProjections() {
    }

    /**
     * 可见性策略的只读调用方投影（匿名传 {@code null} 即得匿名投影）。
     *
     * @param principal 安全链注入的调用方；匿名时为 {@code null}
     * @param roles 安全链投影的命名空间角色；缺省按空处理
     * @return 与 {@code PluginVisibilityPolicy} 判定表逐行对应的投影
     */
    static PluginVisibilityActor actor(PlatformPrincipal principal, Map<Long, NamespaceRole> roles) {
        if (principal == null) {
            return PluginVisibilityActor.anonymous();
        }
        return actor(principal.userId(), roles, isSuperAdmin(principal));
    }

    static PluginVisibilityActor marketActor(String userId, Map<Long, NamespaceRole> roles) {
        return userId == null ? PluginVisibilityActor.anonymous() : actor(userId, roles, false);
    }

    private static PluginVisibilityActor actor(String userId, Map<Long, NamespaceRole> roles, boolean superAdmin) {
        Map<Long, NamespaceRole> safeRoles = roles == null ? Map.of() : roles;
        return PluginVisibilityActor.of(userId, memberNamespaceIds(safeRoles), adminNamespaceIds(safeRoles), superAdmin);
    }

    /** 当前用户所在的空间 id 集合（含 OWNER / ADMIN）：治理侧报告与"空间成员可见"口径都用它。 */
    static Set<Long> memberNamespaceIds(Map<Long, NamespaceRole> roles) {
        return roles == null ? Set.of() : new HashSet<>(roles.keySet());
    }

    /** 平台角色集合；{@code principal.platformRoles()} 缺省时返回空集合而不是 {@code null}。 */
    static Set<String> platformRoles(PlatformPrincipal principal) {
        if (principal == null || principal.platformRoles() == null) {
            return Set.of();
        }
        return principal.platformRoles();
    }

    private static Set<Long> adminNamespaceIds(Map<Long, NamespaceRole> roles) {
        Set<Long> adminIds = new HashSet<>();
        roles.forEach((namespaceId, role) -> {
            if (role == NamespaceRole.OWNER || role == NamespaceRole.ADMIN) {
                adminIds.add(namespaceId);
            }
        });
        return adminIds;
    }

    private static boolean isSuperAdmin(PlatformPrincipal principal) {
        return platformRoles(principal).contains("SUPER_ADMIN");
    }
}
