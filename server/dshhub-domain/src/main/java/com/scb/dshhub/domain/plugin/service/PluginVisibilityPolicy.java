package com.scb.dshhub.domain.plugin.service;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 可见性的唯一判定入口（PRD §8.4，design §3.1 / §16 S23–S24）。
 *
 * <p>纯函数：无状态、不注入仓储、不发事件。详情页、安装文档、图标、包内文件、
 * 站内列表、索引生成六处必须统一调用它，禁止在调用方重写可见性分支。
 * 非 {@code PUBLIC} 是过滤（{@code inIndex=false}），不是构建失败。
 *
 * <p>调用方身份与技能侧 {@code SkillVisibilityChecker#canAccess} 同形：
 * {@code userId + namespaceId → role + platformRoles} 三个参数，不再另造投影对象。
 *
 * <p>四行判定表：
 * <ol>
 *   <li>公开空间 + PUBLIC → 进索引，状态「已上架」</li>
 *   <li>公开空间 + NAMESPACE_ONLY → 过滤，状态「仅命名空间」</li>
 *   <li>任一空间 + PRIVATE → 过滤，状态「私有」</li>
 *   <li>私有空间 + PUBLIC/NAMESPACE_ONLY → 过滤，状态「已通过（仅空间内可见）」</li>
 * </ol>
 */
public final class PluginVisibilityPolicy {

    private PluginVisibilityPolicy() {
    }

    /**
     * 由两个正交维度与调用方算出可见性结论。
     *
     * @param plugin 插件聚合，visibility 必须存在
     * @param namespace 只读的空间公开性投影
     * @param userId 调用方用户 id；匿名传 {@code null}
     * @param namespaceRoles 调用方的 {@code namespaceId → role} 表；{@code null} 按空表处理
     * @param platformRoles 调用方的平台角色码；{@code null} 按空集合处理
     * @return 六处调用方原样消费的判定结果
     */
    public static VisibilityDecision evaluate(Plugin plugin,
                                              PluginNamespaceContext namespace,
                                              String userId,
                                              Map<Long, NamespaceRole> namespaceRoles,
                                              Set<String> platformRoles) {
        Objects.requireNonNull(plugin, "plugin must not be null");
        Objects.requireNonNull(namespace, "namespace must not be null");

        PluginVisibility visibility = Objects.requireNonNull(plugin.getVisibility(),
                "plugin visibility must not be null");
        Map<Long, NamespaceRole> roles = namespaceRoles == null ? Map.of() : namespaceRoles;
        boolean superAdmin = isSuperAdmin(platformRoles);
        boolean author = isAuthor(plugin, userId);
        boolean member = roles.containsKey(namespace.id());
        boolean admin = isAdminOrAbove(roles.get(namespace.id()));

        // 判定表第 3 行：任一空间 + PRIVATE 优先于空间公开性维度。
        // PRIVATE 是「仅作者本人」，普通空间成员身份在这里不生效，只有空间治理者才例外。
        if (visibility == PluginVisibility.PRIVATE) {
            return new VisibilityDecision(
                    false,
                    superAdmin || author || admin,
                    PluginVisibilityI18nKeys.STATUS_PRIVATE,
                    PluginVisibilityI18nKeys.NOTICE_PRIVATE);
        }

        // 判定表第 4 行：私有空间过滤全部可见范围，PUBLIC 也不例外。
        if (!namespace.isPublic()) {
            return new VisibilityDecision(
                    false,
                    superAdmin || author || member,
                    PluginVisibilityI18nKeys.STATUS_SPACE_PRIVATE,
                    PluginVisibilityI18nKeys.NOTICE_SPACE_PRIVATE);
        }

        // 判定表第 2 行：公开空间下的 NAMESPACE_ONLY 不进索引，但空间成员可访问。
        if (visibility == PluginVisibility.NAMESPACE_ONLY) {
            return new VisibilityDecision(
                    false,
                    superAdmin || author || member,
                    PluginVisibilityI18nKeys.STATUS_NAMESPACE_ONLY,
                    PluginVisibilityI18nKeys.NOTICE_NAMESPACE_ONLY);
        }

        // 判定表第 1 行：唯一进索引的组合——公开空间 + PUBLIC。
        return new VisibilityDecision(true, true, PluginVisibilityI18nKeys.STATUS_PUBLISHED, null);
    }

    /**
     * 由「成员 id 集合 + 治理 id 集合」还原角色表。
     *
     * <p>给只有 id 集合、丢了角色名的调用方（搜索侧 {@code SearchVisibilityScope}）用，
     * 让它们也能按三参数口径调用本策略，而不是各自猜可见性条件。
     * 治理集合是成员集合的子集，后写入的 {@code ADMIN} 覆盖 {@code MEMBER}。
     *
     * @param memberNamespaceIds 调用方所在的命名空间 id 集合；{@code null} 按空处理
     * @param adminNamespaceIds 调用方担任 OWNER 或 ADMIN 的命名空间 id 集合；{@code null} 按空处理
     * @return 不可变角色表
     */
    public static Map<Long, NamespaceRole> rolesOf(Set<Long> memberNamespaceIds,
                                                   Set<Long> adminNamespaceIds) {
        if (memberNamespaceIds == null || memberNamespaceIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, NamespaceRole> roles = new HashMap<>();
        Set<Long> admins = adminNamespaceIds == null ? Set.of() : adminNamespaceIds;
        memberNamespaceIds.forEach(namespaceId ->
                roles.put(namespaceId, admins.contains(namespaceId) ? NamespaceRole.ADMIN : NamespaceRole.MEMBER));
        return Map.copyOf(roles);
    }

    private static boolean isAuthor(Plugin plugin, String userId) {
        return userId != null && userId.equals(plugin.getOwnerId());
    }

    private static boolean isAdminOrAbove(NamespaceRole role) {
        return role == NamespaceRole.ADMIN || role == NamespaceRole.OWNER;
    }

    private static boolean isSuperAdmin(Set<String> platformRoles) {
        return platformRoles != null && platformRoles.contains("SUPER_ADMIN");
    }
}
