package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginScanReportResponse;
import com.iflytek.dshhub.dto.PluginScanSummaryResponse;
import com.iflytek.dshhub.service.plugin.PluginQueryService;
import com.iflytek.dshhub.service.plugin.PluginScanSummaryService;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件安全扫描查询控制器。
 */
@RestController
@RequestMapping("/api/v1/plugins")
public class PluginSecurityScanController extends BaseApiController {

    private static final String NO_STORE = "no-store";

    private final PluginScanSummaryService scanSummaryService;
    private final ApiResponseFactory responseFactory;

    /**
     * 创建插件安全扫描查询控制器。
     */
    public PluginSecurityScanController(PluginScanSummaryService scanSummaryService,
                                        ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.scanSummaryService = scanSummaryService;
        this.responseFactory = responseFactory;
    }

    /**
     * 查询插件版本的扫描状态。
     */
    @GetMapping("/{namespace}/{slug}/versions/{version}/security-scan")
    public ResponseEntity<ApiResponse<PluginScanSummaryResponse>> securityScan(
            @PathVariable String namespace,
            @PathVariable String slug,
            @PathVariable String version,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        PluginQueryService.Lookup<PluginScanSummaryResponse> lookup = scanSummaryService.userSummary(
                namespace, slug, version, PluginActorProjections.actor(principal, roles));
        if (!lookup.isFound()) {
            throw new DomainNotFoundException("error.notFound");
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                .body(ok("response.success.read", lookup.value()));
    }

    /**
     * 获取插件完整扫描报告。
     */
    @GetMapping("/scan-reports/{id}")
    public ResponseEntity<ApiResponse<PluginScanReportResponse>> scanReport(
            @PathVariable Long id,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        PluginQueryService.Lookup<PluginScanReportResponse> lookup = scanSummaryService.governanceReport(
                id, principal == null ? null : principal.userId(),
                PluginActorProjections.memberNamespaceIds(roles),
                PluginActorProjections.platformRoles(principal));
        if (lookup.denial() == PluginQueryService.Denial.FORBIDDEN) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (lookup.denial() == PluginQueryService.Denial.NOT_FOUND) {
            throw new DomainNotFoundException("error.notFound");
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                .body(ok("response.success.read", lookup.value()));
    }
}
