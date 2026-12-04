package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginLabelAppService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件标签管理控制器。
 */
@RestController
@RequestMapping({"/api/v1/plugins/{namespace}/{slug}/labels/{labelSlug}", "/api/web/plugins/{namespace}/{slug}/labels/{labelSlug}"})
public class PluginLabelController extends BaseApiController {
    private final PluginLabelAppService pluginLabelAppService;

    /**
     * 创建插件分类标签管理控制器。
     */
    public PluginLabelController(PluginLabelAppService pluginLabelAppService, ApiResponseFactory apiResponseFactory) {
        super(apiResponseFactory);
        this.pluginLabelAppService = pluginLabelAppService;
    }

    /**
     * 添加插件分类标签。
     */
    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "attachPluginLabel")
    public void attach(@PathVariable String namespace, @PathVariable String slug,
                       @PathVariable @Parameter(schema = @Schema(ref = "#/components/schemas/PluginLabelSlug")) String labelSlug,
                       @AuthenticationPrincipal PlatformPrincipal principal,
                       @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
                       HttpServletRequest request) {
        pluginLabelAppService.change(namespace, slug, labelSlug, PluginActorProjections.actor(principal, roles),
                true, AuditRequestContext.from(request));
    }

    /**
     * 移除插件分类标签。
     */
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "detachPluginLabel")
    public void detach(@PathVariable String namespace, @PathVariable String slug,
                       @PathVariable @Parameter(schema = @Schema(ref = "#/components/schemas/PluginLabelSlug")) String labelSlug,
                       @AuthenticationPrincipal PlatformPrincipal principal,
                       @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
                       HttpServletRequest request) {
        pluginLabelAppService.change(namespace, slug, labelSlug, PluginActorProjections.actor(principal, roles),
                false, AuditRequestContext.from(request));
    }
}
