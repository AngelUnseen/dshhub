package com.scb.dshhub.controller.portal;

import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.MySkillSuiteSummaryResponse;
import com.scb.dshhub.dto.MySkillSuiteWorkspaceResponse;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.service.SkillSuiteAppService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 个人技能套件工作台控制器。
 */
@RestController
@Tag(name = "My Skill Suites")
@RequestMapping({"/api/v1/me/suites", "/api/web/me/suites"})
public class MySkillSuiteController extends BaseApiController {

    private final SkillSuiteAppService appService;

    /**
     * 创建个人技能套件工作台控制器。
     */
    public MySkillSuiteController(SkillSuiteAppService appService, ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.appService = appService;
    }

    /**
     * 列出我可管理的技能套件。
     */
    @GetMapping
    @Operation(operationId = "listMySkillSuites", summary = "List Suite versions manageable by the current user")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Manageable Suite page returned")
    public ApiResponse<PageResponse<MySkillSuiteSummaryResponse>> list(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles
    ) {
        return ok("response.success.read", appService.listMine(
                userId, roles == null ? Map.of() : roles, q, page, size));
    }

    /**
     * 获取我的套件工作区。
     */
    @GetMapping("/workspace")
    @Operation(operationId = "listMySkillSuiteWorkspace", summary = "List owner workbench with merged Suite creation progress")
    public ApiResponse<MySkillSuiteWorkspaceResponse> workspace(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String state,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "12") int size,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles
    ) {
        return ok("response.success.read", appService.workspace(
                userId, roles == null ? Map.of() : roles, q, state, page, size));
    }
}
