package com.scb.dshhub.controller.admin;

import com.scb.dshhub.dto.UserOptionsResponse;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.auth.local.PasswordResetService;
import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.dto.AdminUserMutationResponse;
import com.scb.dshhub.dto.AdminUserCreateRequest;
import com.scb.dshhub.dto.AdminUserRoleUpdateRequest;
import com.scb.dshhub.dto.AdminUserStatusUpdateRequest;
import com.scb.dshhub.dto.AdminUserSummaryResponse;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.service.AdminUserAppService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 平台用户管理控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/users")
public class UserManagementController extends BaseApiController {

    private final AdminUserAppService adminUserAppService;
    private final PasswordResetService passwordResetService;

    /**
     * 创建平台用户管理控制器。
     */
    public UserManagementController(AdminUserAppService adminUserAppService,
                                    PasswordResetService passwordResetService,
                                    ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.adminUserAppService = adminUserAppService;
        this.passwordResetService = passwordResetService;
    }

    @GetMapping("/options")
    @PreAuthorize("hasAnyRole('AUDITOR', 'USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<UserOptionsResponse> userOptions(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ok("response.success.read", adminUserAppService.userOptions(q, Math.max(0, page), Math.min(100, Math.max(1, size))));
    }

    /**
     * 列出用户。
     */
    @GetMapping
    @PreAuthorize("hasAnyRole('USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<PageResponse<AdminUserSummaryResponse>> listUsers(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ok("response.success.read", adminUserAppService.listUsers(search, status, page, size));
    }

    /**
     * 创建本地用户。
     */
    @PostMapping
    @PreAuthorize("hasAnyRole('USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<AdminUserMutationResponse> createUser(@Valid @RequestBody AdminUserCreateRequest request) {
        return ok("response.success.created",
                adminUserAppService.createUser(request.username(), request.password(), request.email()));
    }

    /**
     * 更新用户角色。
     */
    @PutMapping("/{userId}/role")
    @PreAuthorize("hasAnyRole('USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<AdminUserMutationResponse> updateUserRole(
            @PathVariable String userId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @Valid @RequestBody AdminUserRoleUpdateRequest request) {
        return ok("response.success.updated",
                adminUserAppService.updateUserRole(userId, request.role(), principal.platformRoles()));
    }

    /**
     * 更新账号状态。
     */
    @PutMapping("/{userId}/status")
    @PreAuthorize("hasAnyRole('USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<AdminUserMutationResponse> updateUserStatus(
            @PathVariable String userId,
            @Valid @RequestBody AdminUserStatusUpdateRequest request) {
        return ok("response.success.updated", adminUserAppService.updateUserStatus(userId, request.status()));
    }

    /**
     * 审批用户。
     */
    @PostMapping("/{userId}/approve")
    @PreAuthorize("hasAnyRole('USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<AdminUserMutationResponse> approveUser(@PathVariable String userId) {
        return ok("response.success.updated", adminUserAppService.updateUserStatus(userId, "ACTIVE"));
    }

    /**
     * 禁用账号。
     */
    @PostMapping("/{userId}/disable")
    @PreAuthorize("hasAnyRole('USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<AdminUserMutationResponse> disableUser(@PathVariable String userId) {
        return ok("response.success.updated", adminUserAppService.updateUserStatus(userId, "DISABLED"));
    }

    /**
     * 启用账号。
     */
    @PostMapping("/{userId}/enable")
    @PreAuthorize("hasAnyRole('USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<AdminUserMutationResponse> enableUser(@PathVariable String userId) {
        return ok("response.success.updated", adminUserAppService.updateUserStatus(userId, "ACTIVE"));
    }

    /**
     * 发起密码重置。
     */
    @PostMapping("/{userId}/password-reset")
    @PreAuthorize("hasAnyRole('USER_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<Void> triggerPasswordReset(@PathVariable String userId,
                                                  @AuthenticationPrincipal PlatformPrincipal principal) {
        requiredLogin(principal);
        passwordResetService.adminTriggerPasswordReset(userId, principal.userId());
        return ok("response.auth.password.reset.requested", null);
    }
}
