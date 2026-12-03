package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.RbacService;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.governance.GovernanceNotificationService;
import com.iflytek.dshhub.domain.governance.UserNotification;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.GovernanceActivityItemResponse;
import com.iflytek.dshhub.dto.GovernanceInboxItemResponse;
import com.iflytek.dshhub.dto.GovernanceNotificationResponse;
import com.iflytek.dshhub.dto.GovernanceSummaryResponse;
import com.iflytek.dshhub.dto.PageResponse;
import com.iflytek.dshhub.service.GovernanceWorkbenchAppService;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 治理工作台控制器。
 */
@RestController
@RequestMapping({"/api/v1/governance", "/api/web/governance"})
public class GovernanceController extends BaseApiController {

    private final GovernanceWorkbenchAppService governanceWorkbenchAppService;
    private final RbacService rbacService;
    private final GovernanceNotificationService governanceNotificationService;

    /**
     * 创建治理工作台控制器。
     */
    public GovernanceController(GovernanceWorkbenchAppService governanceWorkbenchAppService,
                                RbacService rbacService,
                                GovernanceNotificationService governanceNotificationService,
                                ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.governanceWorkbenchAppService = governanceWorkbenchAppService;
        this.rbacService = rbacService;
        this.governanceNotificationService = governanceNotificationService;
    }

    /**
     * 获取治理概览。
     */
    @GetMapping("/summary")
    public ApiResponse<GovernanceSummaryResponse> summary(
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok(
                "response.success.read",
                governanceWorkbenchAppService.getSummary(userId, userNsRoles != null ? userNsRoles : Map.of(), roles(userId))
        );
    }

    /**
     * 查询治理待办。
     */
    @GetMapping("/inbox")
    public ApiResponse<PageResponse<GovernanceInboxItemResponse>> inbox(
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ok(
                "response.success.read",
                governanceWorkbenchAppService.listInbox(
                        userId,
                        userNsRoles != null ? userNsRoles : Map.of(),
                        roles(userId),
                        type,
                        page,
                        size
                )
        );
    }

    /**
     * 查询治理动态。
     */
    @GetMapping("/activity")
    public ApiResponse<PageResponse<GovernanceActivityItemResponse>> activity(
            @RequestAttribute("userId") String userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ok("response.success.read", governanceWorkbenchAppService.listActivity(roles(userId), page, size));
    }

    /**
     * 查询治理通知。
     */
    @GetMapping("/notifications")
    public ApiResponse<PageResponse<GovernanceNotificationResponse>> notifications(
            @RequestAttribute("userId") String userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        org.springframework.data.domain.Page<UserNotification> notifications = governanceNotificationService.listNotifications(userId, page, size);
        return ok(
                "response.success.read",
                PageResponse.from(notifications.map(this::toNotificationResponse))
        );
    }

    /**
     * 标记治理通知已读。
     */
    @PostMapping("/notifications/{id}/read")
    public ApiResponse<GovernanceNotificationResponse> markNotificationRead(
            @PathVariable Long id,
            @RequestAttribute("userId") String userId) {
        return ok("response.success.updated", toNotificationResponse(governanceNotificationService.markRead(id, userId)));
    }

    /**
     * 获取命名空间角色。
     */
    private Set<String> roles(String userId) {
        return rbacService.getUserRoleCodes(userId);
    }

    /**
     * 转换治理通知响应。
     */
    private GovernanceNotificationResponse toNotificationResponse(UserNotification notification) {
        return new GovernanceNotificationResponse(
                notification.getId(),
                notification.getCategory(),
                notification.getEntityType(),
                notification.getEntityId(),
                notification.getTitle(),
                notification.getBodyJson(),
                notification.getStatus().name(),
                notification.getCreatedAt() != null ? notification.getCreatedAt().toString() : null,
                notification.getReadAt() != null ? notification.getReadAt().toString() : null
        );
    }
}
