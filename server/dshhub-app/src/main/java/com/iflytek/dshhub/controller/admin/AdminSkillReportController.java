package com.iflytek.dshhub.controller.admin;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.report.SkillReportDisposition;
import com.iflytek.dshhub.domain.report.SkillReportService;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.dto.AdminSkillReportActionRequest;
import com.iflytek.dshhub.dto.AdminSkillReportSummaryResponse;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PageResponse;
import com.iflytek.dshhub.dto.SkillReportMutationResponse;
import com.iflytek.dshhub.service.AdminSkillReportAppService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 技能举报管理控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/skill-reports")
public class AdminSkillReportController extends BaseApiController {

    private final AdminSkillReportAppService adminSkillReportAppService;
    private final SkillReportService skillReportService;

    /**
     * 创建技能举报管理控制器。
     */
    public AdminSkillReportController(AdminSkillReportAppService adminSkillReportAppService,
                                      SkillReportService skillReportService,
                                      ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.adminSkillReportAppService = adminSkillReportAppService;
        this.skillReportService = skillReportService;
    }

    /**
     * 列出技能举报。
     */
    @GetMapping
    @PreAuthorize("hasAnyRole('SKILL_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<PageResponse<AdminSkillReportSummaryResponse>> listReports(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ok("response.success", adminSkillReportAppService.listReports(status, page, size));
    }

    /**
     * 处理举报。
     */
    @PostMapping("/{reportId}/resolve")
    @PreAuthorize("hasAnyRole('SKILL_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<SkillReportMutationResponse> resolveReport(@PathVariable Long reportId,
                                                                  @RequestBody(required = false) AdminSkillReportActionRequest request,
                                                                  @AuthenticationPrincipal PlatformPrincipal principal,
                                                                  HttpServletRequest httpRequest) {
        SkillReportDisposition disposition = request != null && request.disposition() != null
                ? SkillReportDisposition.valueOf(request.disposition().trim().toUpperCase())
                : SkillReportDisposition.RESOLVE_ONLY;
        if (disposition == SkillReportDisposition.RESOLVE_AND_HIDE && !principal.platformRoles().contains("SUPER_ADMIN")) {
            throw new DomainForbiddenException("error.skill.lifecycle.noPermission");
        }
        var report = skillReportService.resolveReport(
                reportId,
                principal.userId(),
                disposition,
                request != null ? request.comment() : null,
                httpRequest.getRemoteAddr(),
                httpRequest.getHeader("User-Agent")
        );
        return ok("response.success.updated", new SkillReportMutationResponse(report.getId(), report.getStatus().name()));
    }

    /**
     * 驳回举报。
     */
    @PostMapping("/{reportId}/dismiss")
    @PreAuthorize("hasAnyRole('SKILL_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<SkillReportMutationResponse> dismissReport(@PathVariable Long reportId,
                                                                  @RequestBody(required = false) AdminSkillReportActionRequest request,
                                                                  @AuthenticationPrincipal PlatformPrincipal principal,
                                                                  HttpServletRequest httpRequest) {
        var report = skillReportService.dismissReport(
                reportId,
                principal.userId(),
                request != null ? request.comment() : null,
                httpRequest.getRemoteAddr(),
                httpRequest.getHeader("User-Agent")
        );
        return ok("response.success.updated", new SkillReportMutationResponse(report.getId(), report.getStatus().name()));
    }
}
