package com.iflytek.dshhub.domain.review;

import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.namespace.NamespaceType;
import com.iflytek.dshhub.domain.skill.Skill;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

/**
 * Centralizes review and promotion permission checks derived from namespace and platform roles.
 */
@Component
public class ReviewPermissionChecker {

    public boolean canSubmitReview(Long namespaceId,
                                   Map<Long, NamespaceRole> userNamespaceRoles) {
        NamespaceRole role = userNamespaceRoles.get(namespaceId);
        return role == NamespaceRole.OWNER
                || role == NamespaceRole.ADMIN
                || role == NamespaceRole.MEMBER;
    }

    public boolean canReview(ReviewTask task,
                             String userId,
                             NamespaceType namespaceType,
                             Map<Long, NamespaceRole> userNamespaceRoles,
                             Set<String> platformRoles) {
        if (task.getSubjectType() == ReviewSubjectType.PLUGIN_VERSION) {
            return canSelfReviewNamespace(task.getNamespaceId(), namespaceType, userNamespaceRoles);
        }
        if (task.getSubmittedBy().equals(userId)) {
            return platformRoles.contains("SUPER_ADMIN")
                    || canSelfReviewNamespace(task.getNamespaceId(), namespaceType, userNamespaceRoles);
        }
        return canReviewNamespace(task.getNamespaceId(), namespaceType, userNamespaceRoles, platformRoles);
    }

    public boolean canSubmitForReview(Skill skill,
                                      String userId,
                                      Map<Long, NamespaceRole> userNamespaceRoles,
                                      Set<String> platformRoles) {
        if (skill.getOwnerId().equals(userId)) {
            return true;
        }
        if (hasPlatformReviewRole(platformRoles)) {
            return true;
        }

        NamespaceRole role = userNamespaceRoles.get(skill.getNamespaceId());
        return role == NamespaceRole.ADMIN || role == NamespaceRole.OWNER;
    }

    public boolean canViewReview(ReviewTask task,
                                 String userId,
                                 NamespaceType namespaceType,
                                 Map<Long, NamespaceRole> userNamespaceRoles,
                                 Set<String> platformRoles) {
        if (task.getSubjectType() == ReviewSubjectType.PLUGIN_VERSION && hasPlatformReviewRole(platformRoles)) {
            return true;
        }
        if (task.getSubmittedBy().equals(userId)) {
            return true;
        }
        return canReview(task, userId, namespaceType, userNamespaceRoles, platformRoles);
    }

    public boolean canReviewNamespace(Long namespaceId,
                                      NamespaceType namespaceType,
                                      Map<Long, NamespaceRole> userNamespaceRoles,
                                      Set<String> platformRoles) {
        if (hasPlatformReviewRole(platformRoles)) {
            return true;
        }
        if (namespaceType != NamespaceType.TEAM) {
            return false;
        }

        NamespaceRole role = userNamespaceRoles.get(namespaceId);
        return role == NamespaceRole.OWNER || role == NamespaceRole.ADMIN;
    }

    public boolean canManageNamespaceReviews(Long namespaceId,
                                             NamespaceType namespaceType,
                                             Map<Long, NamespaceRole> userNamespaceRoles,
                                             Set<String> platformRoles) {
        return canReviewNamespace(namespaceId, namespaceType, userNamespaceRoles, platformRoles);
    }

    public boolean canReadReview(ReviewTask task,
                                 String userId,
                                 NamespaceType namespaceType,
                                 Map<Long, NamespaceRole> userNamespaceRoles,
                                 Set<String> platformRoles) {
        return canViewReview(task, userId, namespaceType, userNamespaceRoles, platformRoles);
    }

    public boolean canSubmitPromotion(Skill sourceSkill,
                                      String userId,
                                      Map<Long, NamespaceRole> userNamespaceRoles,
                                      Set<String> platformRoles) {
        return canSubmitForReview(sourceSkill, userId, userNamespaceRoles, platformRoles);
    }

    public boolean canSubmitPromotion(Skill sourceSkill,
                                      String userId,
                                      Map<Long, NamespaceRole> userNamespaceRoles) {
        return canSubmitPromotion(sourceSkill, userId, userNamespaceRoles, Set.of());
    }

    public boolean canReviewPromotion(
            PromotionRequest request,
            String userId,
            Set<String> platformRoles) {
        if (request.getSubmittedBy().equals(userId)) {
            return platformRoles.contains("SUPER_ADMIN");
        }
        return hasPlatformReviewRole(platformRoles);
    }

    public boolean canViewPromotion(PromotionRequest request,
                                    String userId,
                                    Set<String> platformRoles) {
        if (request.getSubmittedBy().equals(userId)) {
            return true;
        }
        return canReviewPromotion(request, userId, platformRoles);
    }

    public boolean canListPendingPromotions(Set<String> platformRoles) {
        return hasPlatformReviewRole(platformRoles);
    }

    public boolean canReadPromotion(PromotionRequest request,
                                    String userId,
                                    Set<String> platformRoles) {
        return canViewPromotion(request, userId, platformRoles);
    }

    private boolean hasPlatformReviewRole(Set<String> platformRoles) {
        return platformRoles.contains("SKILL_ADMIN")
                || platformRoles.contains("SUPER_ADMIN");
    }

    private boolean canSelfReviewNamespace(Long namespaceId,
                                           NamespaceType namespaceType,
                                           Map<Long, NamespaceRole> userNamespaceRoles) {
        if (namespaceType != NamespaceType.TEAM) {
            return false;
        }

        NamespaceRole role = userNamespaceRoles.get(namespaceId);
        return role == NamespaceRole.OWNER || role == NamespaceRole.ADMIN;
    }
}
