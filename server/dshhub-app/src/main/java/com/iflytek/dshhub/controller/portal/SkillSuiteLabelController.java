package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.MessageResponse;
import com.iflytek.dshhub.dto.SkillLabelDto;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.SkillSuiteLabelAppService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 技能套件分类标签管理控制器。
 */
@RestController
@Tag(name = "Skill Suite Labels")
@RequestMapping({
        "/api/v1/suites/{namespace}/{slug}/labels",
        "/api/web/suites/{namespace}/{slug}/labels"
})
public class SkillSuiteLabelController extends BaseApiController {

    private final SkillSuiteLabelAppService appService;

    /**
     * 创建技能套件分类标签管理控制器。
     */
    public SkillSuiteLabelController(
            SkillSuiteLabelAppService appService,
            ApiResponseFactory responseFactory
    ) {
        super(responseFactory);
        this.appService = appService;
    }

    /**
     * 列出套件分类标签。
     */
    @GetMapping
    @Operation(operationId = "listSkillSuiteLabels", summary = "List direct labels on one visible Suite")
    public ApiResponse<List<SkillLabelDto>> listLabels(
            @PathVariable String namespace,
            @PathVariable String slug,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", appService.listLabels(
                namespace, slug, userId, roles(namespaceRoles), platformRoles(principal)));
    }

    /**
     * 添加套件分类标签。
     */
    @PutMapping("/{labelSlug}")
    @Operation(operationId = "attachSkillSuiteLabel", summary = "Attach an existing Registry label to a Suite")
    public ApiResponse<SkillLabelDto> attachLabel(
            @PathVariable String namespace,
            @PathVariable String slug,
            @PathVariable String labelSlug,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request
    ) {
        return ok("response.success.updated", appService.attachLabel(
                namespace, slug, labelSlug, userId, roles(namespaceRoles),
                platformRoles(principal), AuditRequestContext.from(request)));
    }

    /**
     * 移除套件分类标签。
     */
    @DeleteMapping("/{labelSlug}")
    @Operation(operationId = "detachSkillSuiteLabel", summary = "Detach a Registry label from a Suite")
    public ApiResponse<MessageResponse> detachLabel(
            @PathVariable String namespace,
            @PathVariable String slug,
            @PathVariable String labelSlug,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request
    ) {
        return ok("response.success.deleted", appService.detachLabel(
                namespace, slug, labelSlug, userId, roles(namespaceRoles),
                platformRoles(principal), AuditRequestContext.from(request)));
    }

    /**
     * 获取命名空间角色。
     */
    private Map<Long, NamespaceRole> roles(Map<Long, NamespaceRole> roles) {
        return roles == null ? Map.of() : roles;
    }

    /**
     * 获取平台角色。
     */
    private Set<String> platformRoles(PlatformPrincipal principal) {
        return principal == null || principal.platformRoles() == null
                ? Set.of()
                : principal.platformRoles();
    }
}
