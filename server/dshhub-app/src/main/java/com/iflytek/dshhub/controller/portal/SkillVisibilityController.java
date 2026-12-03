package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.skill.SkillVisibility;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.SkillVisibilityAppService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/**
 * 技能可见性管理控制器。
 */
@RestController
@RequestMapping({"/api/v1/skills", "/api/web/skills"})
public class SkillVisibilityController extends BaseApiController {
    private final SkillVisibilityAppService service;

    /**
     * 创建技能可见性管理控制器。
     */
    public SkillVisibilityController(SkillVisibilityAppService service, ApiResponseFactory responses) {
        super(responses); this.service = service;
    }

    /**
     * 查询技能可见性。
     */
    @io.swagger.v3.oas.annotations.Operation(operationId = "getSkillVisibility")
    @GetMapping("/{namespace}/{slug}/visibility")
    public ApiResponse<SkillVisibilityAppService.Result> current(@PathVariable String namespace,
            @PathVariable String slug, @RequestAttribute("userId") String actor,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        return ok("response.success", service.current(namespace, slug, actor, roles));
    }

    /**
     * 修改技能可见性。
     */
    @io.swagger.v3.oas.annotations.Operation(operationId = "changeSkillVisibility")
    @PostMapping("/{namespace}/{slug}/visibility")
    public ApiResponse<SkillVisibilityAppService.Result> change(@PathVariable String namespace,
            @PathVariable String slug, @Valid @RequestBody ChangeVisibilityRequest request,
            @RequestAttribute("userId") String actor,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest http) {
        return ok("response.success.updated", service.change(namespace, slug, request.visibility(), actor,
                roles, AuditRequestContext.from(http)));
    }

    public record ChangeVisibilityRequest(@NotNull SkillVisibility visibility) {}
}
