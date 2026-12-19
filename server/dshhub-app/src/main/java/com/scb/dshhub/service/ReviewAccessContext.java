package com.scb.dshhub.service;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import java.util.Map;
import java.util.Set;

/**
 * 审核详情的授权上下文：技能与插件审核共用同一套加载、校验与错误口径。
 *
 * <p>统一顺序：审核任务不存在 → 404 {@code review_task.not_found}；
 * 命名空间不存在 → 404 {@code namespace.not_found}；
 * 无查看权限 → 403 {@code review.no_permission}。
 */
public record ReviewAccessContext(ReviewTask task, Namespace namespace, String userId, boolean reviewer) {

    @FunctionalInterface
    public interface Checker {
        boolean canView(ReviewTask task, String userId, NamespaceType namespaceType,
                        Map<Long, NamespaceRole> userNsRoles, Set<String> platformRoles);
    }

    public static ReviewAccessContext load(Long reviewId,
                                            String userId,
                                            Map<Long, NamespaceRole> userNsRoles,
                                            ReviewTaskRepository reviewTaskRepository,
                                            NamespaceRepository namespaceRepository,
                                            RbacService rbacService,
                                            Checker viewChecker,
                                            Checker reviewChecker) {
        ReviewTask task = reviewTaskRepository.findById(reviewId)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", reviewId));
        return load(task, userId, userNsRoles, namespaceRepository, rbacService, viewChecker, reviewChecker);
    }

    public static ReviewAccessContext load(ReviewTask task,
                                            String userId,
                                            Map<Long, NamespaceRole> userNsRoles,
                                            NamespaceRepository namespaceRepository,
                                            RbacService rbacService,
                                            Checker viewChecker,
                                            Checker reviewChecker) {
        Namespace namespace = namespaceRepository.findById(task.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", task.getNamespaceId()));
        Map<Long, NamespaceRole> namespaceRoles = userNsRoles != null ? userNsRoles : Map.of();
        Set<String> platformRoles = rbacService.getUserRoleCodes(userId);
        if (!viewChecker.canView(task, userId, namespace.getType(), namespaceRoles, platformRoles)) {
            throw new DomainForbiddenException("review.no_permission");
        }
        return new ReviewAccessContext(task, namespace, userId,
                reviewChecker.canView(task, userId, namespace.getType(), namespaceRoles, platformRoles));
    }
}
