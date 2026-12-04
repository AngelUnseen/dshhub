package com.scb.dshhub.controller.admin;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.dto.AdminPluginOwnerTransferRequest;
import com.scb.dshhub.dto.AdminPluginOwnerTransferResponse;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginGovernanceService;
import com.scb.dshhub.service.plugin.PluginGovernanceService.Actor;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Set;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 插件的平台级治理 API；当前仅暴露 SUPER_ADMIN 的归属人转移。 */
@RestController
@RequestMapping("/api/v1/admin/plugins")
public class AdminPluginController extends BaseApiController {

    private final PluginGovernanceService governance;

    public AdminPluginController(ApiResponseFactory responseFactory, PluginGovernanceService governance) {
        super(responseFactory);
        this.governance = governance;
    }

    /**
     * 转移插件归属人：只改 owner_id，created_by 不变。
     */
    @PostMapping("/{namespace}/{slug}/owner")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(operationId = "transferPluginOwner")
    public ApiResponse<AdminPluginOwnerTransferResponse> transferOwner(
            @PathVariable String namespace,
            @PathVariable String slug,
            @Valid @RequestBody AdminPluginOwnerTransferRequest body,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request) {
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated");
        }
        Actor actor = new Actor(PluginVisibilityActor.of(principal.userId(), Set.of(), true), true);
        governance.transferOwner(namespace, slug, body.ownerId(), actor, AuditRequestContext.from(request));
        return ok("response.success.updated",
                new AdminPluginOwnerTransferResponse(namespace, slug, body.ownerId().trim()));
    }
}
