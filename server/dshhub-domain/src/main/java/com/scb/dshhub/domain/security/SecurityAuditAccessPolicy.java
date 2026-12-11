package com.scb.dshhub.domain.security;

import java.util.Objects;
import java.util.Set;

/**
 * 审计记录的读取口径（谁能看扫描证据）。
 *
 * <p>为什么保留为一个独立的纯函数：它是"谁能看证据"的唯一答案，判定一旦被复制成两份，
 * 总会有一份忘记加平台治理角色，或者反过来把空间成员判成匿名可读。放行集合与技能侧
 * {@code SecurityAuditController#canViewAudit} 逐项一致：平台 {@code SUPER_ADMIN} /
 * {@code SKILL_ADMIN}、版本创建者本人、版本所属空间的成员（含 {@code OWNER} / {@code ADMIN}）。
 *
 * <p>刻意<b>不</b>放行"任何人只要有 id 就能读"：审计 id 是自增的，可枚举。
 */
public final class SecurityAuditAccessPolicy {

    /** 平台治理角色：可读全部审计（与技能侧控制器同口径）。 */
    public static final String SUPER_ADMIN = "SUPER_ADMIN";
    public static final String SKILL_ADMIN = "SKILL_ADMIN";

    private SecurityAuditAccessPolicy() {
    }

    /**
     * 判定一次审计读取。
     *
     * @param namespaceId 该版本所属空间 id；{@code null} 表示无法解析（按拒绝处理）
     * @param createdBy 版本创建者用户 id
     * @param userId 当前用户 id；{@code null} 表示匿名
     * @param memberNamespaceIds 当前用户所在空间 id 集合（含 OWNER / ADMIN）
     * @param platformRoles 当前用户平台角色集合；{@code null} 视为空
     * @return 是否允许读取
     */
    public static boolean canRead(Long namespaceId,
                                  String createdBy,
                                  String userId,
                                  Set<Long> memberNamespaceIds,
                                  Set<String> platformRoles) {
        Set<String> roles = platformRoles == null ? Set.of() : platformRoles;
        if (roles.contains(SUPER_ADMIN) || roles.contains(SKILL_ADMIN)) {
            return true;
        }
        // 匿名一律拒绝：这条端点需要登录，这里再判一次是因为"控制器忘了取 principal"很容易回归。
        if (userId == null || userId.isBlank()) {
            return false;
        }
        if (Objects.equals(userId, createdBy)) {
            return true;
        }
        if (namespaceId == null) {
            // 空间解析不出来时宁可拒绝：把"数据不完整"当成"谁都能看"是最糟的默认值。
            return false;
        }
        return memberNamespaceIds != null && memberNamespaceIds.contains(namespaceId);
    }
}
