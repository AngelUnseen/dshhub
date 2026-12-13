package com.scb.dshhub.domain.skill;

import com.scb.dshhub.domain.namespace.NamespaceRole;

import java.util.Map;
import java.util.Set;

/**
 * Evaluates whether a caller may read a skill based on publication state, visibility, ownership,
 * and namespace roles.
 *
 * <p>「未上架」（尚无已上架版本，{@code latestVersionId} 为空）不是可见性维度，而是发布门槛：
 * 门户详情里只对作者本人与平台审核角色额外放开，见 {@link #canReadDetail}。
 * 审核角色与技能审核工作台（{@code AdminSkillReviewController}）同一口径：
 * {@code SKILL_ADMIN} / {@code SUPER_ADMIN}。
 */
public class SkillVisibilityChecker {

    /**
     * 平台审核角色码：与技能审核工作台、审核通知收件人同一口径。
     *
     * <p>这是「能看未上架内容」的依据，不等于写权限——审核角色对他人技能同样只读。
     */
    public static final Set<String> PLATFORM_REVIEWER_ROLES = Set.of("SKILL_ADMIN", "SUPER_ADMIN");

    public boolean canAccess(Skill skill, String currentUserId, Map<Long, NamespaceRole> userNamespaceRoles) {
        return canAccess(skill, currentUserId, userNamespaceRoles, Set.of());
    }

    public boolean canAccess(Skill skill, String currentUserId, Map<Long, NamespaceRole> userNamespaceRoles, Set<String> platformRoles) {
        Map<Long, NamespaceRole> roles = userNamespaceRoles != null ? userNamespaceRoles : Map.of();
        if (isSuperAdmin(platformRoles)) {
            return true;
        }
        if (skill.isHidden()) {
            return isOwner(skill, currentUserId) || isAdminOrAbove(roles.get(skill.getNamespaceId()));
        }
        if (skill.getLatestVersionId() == null) {
            return isOwner(skill, currentUserId);
        }
        return switch (skill.getVisibility()) {
            case PUBLIC -> true;
            case NAMESPACE_ONLY -> isOwner(skill, currentUserId) || roles.containsKey(skill.getNamespaceId());
            case PRIVATE -> isOwner(skill, currentUserId) || isAdminOrAbove(roles.get(skill.getNamespaceId()));
        };
    }

    /**
     * 门户详情页的读取口径：在 {@link #canAccess} 之上，额外让平台审核角色打开「未上架」技能。
     *
     * <p>刻意不复用四参 {@code canAccess}：那里的 {@code SUPER_ADMIN} 短路会把已上架的
     * PRIVATE / 隐藏技能也带进来，而门户详情维持既有策略——超管走治理台看非公开内容，
     * 门户不因平台身份外扩。审核口径只覆盖「还没有已上架版本」这一种情形。
     */
    public boolean canReadDetail(Skill skill, String currentUserId, Map<Long, NamespaceRole> userNamespaceRoles,
                                 Set<String> platformRoles) {
        if (canAccess(skill, currentUserId, userNamespaceRoles)) {
            return true;
        }
        return !skill.isHidden()
                && skill.getLatestVersionId() == null
                && isPlatformReviewer(platformRoles);
    }

    /**
     * 是否为平台审核角色（能看到别人未上架 / 待审核的技能）。
     */
    public static boolean isPlatformReviewer(Set<String> platformRoles) {
        return platformRoles != null && platformRoles.stream().anyMatch(PLATFORM_REVIEWER_ROLES::contains);
    }

    private boolean isOwner(Skill skill, String currentUserId) {
        return currentUserId != null && skill.getOwnerId().equals(currentUserId);
    }

    private boolean isAdminOrAbove(NamespaceRole role) {
        return role == NamespaceRole.ADMIN || role == NamespaceRole.OWNER;
    }

    private boolean isSuperAdmin(Set<String> platformRoles) {
        return platformRoles != null && platformRoles.contains("SUPER_ADMIN");
    }
}
