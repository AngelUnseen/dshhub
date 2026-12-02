package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PageResponse;
import com.iflytek.dshhub.dto.PluginReportSubmitRequest;
import com.iflytek.dshhub.dto.PluginReportSubmitResponse;
import com.iflytek.dshhub.dto.PluginReportSummaryResponse;
import com.iflytek.dshhub.ratelimit.RateLimit;
import com.iflytek.dshhub.repository.PluginReportQueryRepository;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.plugin.PluginReportAppService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/plugins")
public class PluginReportController extends BaseApiController {
    private static final int MAX_PAGE_SIZE = 100;

    private final PluginReportAppService reports;
    private final PluginReportQueryRepository query;

    public PluginReportController(PluginReportAppService reports, PluginReportQueryRepository query,
                                  ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.reports = reports;
        this.query = query;
    }

    @PostMapping("/{namespace}/{slug}/report")
    @PreAuthorize("isAuthenticated()")
    @RateLimit(category = "plugin-report", authenticated = 5, windowSeconds = 3600)
    public ApiResponse<PluginReportSubmitResponse> submitPluginReport(
            @PathVariable String namespace, @PathVariable String slug,
            @Valid @RequestBody PluginReportSubmitRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest httpRequest) {
        long id = reports.submit(namespace, slug, request.reasonCode(), request.details(), request.version(),
                PluginActorProjections.actor(principal, roles), AuditRequestContext.from(httpRequest));
        return ok("response.success.created", new PluginReportSubmitResponse(id));
    }

    @GetMapping("/reports")
    @PreAuthorize("hasAnyRole('SKILL_ADMIN', 'SUPER_ADMIN')")
    public ApiResponse<PageResponse<PluginReportSummaryResponse>> listPluginReports(
            @RequestParam(required = false) Long pluginId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate since,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        int pageSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        int pageIndex = Math.clamp(page, 0, Integer.MAX_VALUE / pageSize);
        var from = since == null ? null : since.atStartOfDay().toInstant(ZoneOffset.UTC);
        return ok("response.success.read",
                PageResponse.from(query.list(pluginId, from, PageRequest.of(pageIndex, pageSize))));
    }
}
