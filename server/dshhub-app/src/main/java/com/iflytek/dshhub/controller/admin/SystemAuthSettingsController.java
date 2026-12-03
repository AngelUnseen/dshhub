package com.iflytek.dshhub.controller.admin;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.ExternalRoleGrantCreateRequest;
import com.iflytek.dshhub.dto.ExternalRoleGrantRuleResponse;
import com.iflytek.dshhub.dto.ExternalRoleGrantUpdateRequest;
import com.iflytek.dshhub.dto.PlatformRoleResponse;
import com.iflytek.dshhub.dto.SystemAuthSettingsResponse;
import com.iflytek.dshhub.dto.SystemAuthSettingsUpdateRequest;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.SystemAuthSettingsAppService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 系统认证设置控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/system-config")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class SystemAuthSettingsController extends BaseApiController {
    private final SystemAuthSettingsAppService service;

    /**
     * 创建系统认证设置控制器。
     */
    public SystemAuthSettingsController(SystemAuthSettingsAppService service, ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.service = service;
    }

    /**
     * 查询本地认证设置。
     */
    @GetMapping("/auth/local")
    public ApiResponse<SystemAuthSettingsResponse> getLocalSettings() {
        return ok("response.success.read", service.getLocalSettings());
    }

    /**
     * 更新本地认证设置。
     */
    @PutMapping("/auth/local")
    public ApiResponse<SystemAuthSettingsResponse> updateLocalSettings(
            @Valid @RequestBody SystemAuthSettingsUpdateRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest httpRequest) {
        return ok("response.success.updated", service.updateLocalSettings(
                request, principal.userId(), AuditRequestContext.from(httpRequest)));
    }

    /**
     * 列出平台角色。
     */
    @GetMapping("/roles")
    public ApiResponse<List<PlatformRoleResponse>> listRoles() {
        return ok("response.success.read", service.listRoles());
    }

    /**
     * 列出角色授权。
     */
    @GetMapping("/role-grants")
    public ApiResponse<List<ExternalRoleGrantRuleResponse>> listRoleGrants() {
        return ok("response.success.read", service.listRules());
    }

    /**
     * 创建角色授权。
     */
    @PostMapping("/role-grants")
    public ApiResponse<ExternalRoleGrantRuleResponse> createRoleGrant(
            @Valid @RequestBody ExternalRoleGrantCreateRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest httpRequest) {
        return ok("response.success.created", service.createRule(
                request, principal.userId(), AuditRequestContext.from(httpRequest)));
    }

    /**
     * 更新角色授权。
     */
    @PutMapping("/role-grants/{id}")
    public ApiResponse<ExternalRoleGrantRuleResponse> updateRoleGrant(
            @PathVariable long id,
            @Valid @RequestBody ExternalRoleGrantUpdateRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest httpRequest) {
        return ok("response.success.updated", service.updateRule(
                id, request, principal.userId(), AuditRequestContext.from(httpRequest)));
    }

    /**
     * 停用角色授权。
     */
    @DeleteMapping("/role-grants/{id}")
    public ApiResponse<ExternalRoleGrantRuleResponse> disableRoleGrant(
            @PathVariable long id,
            @RequestParam long version,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest httpRequest) {
        return ok("response.success.updated", service.disableRule(
                id, version, principal.userId(), AuditRequestContext.from(httpRequest)));
    }
}
