package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginScanReportResponse;
import com.scb.dshhub.dto.PluginScanSummaryResponse;
import com.scb.dshhub.service.plugin.PluginQueryService;
import com.scb.dshhub.service.plugin.PluginScanSummaryService;
import java.util.Map;
import java.util.Set;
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
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginSecurityScanController extends BaseApiController {

    private final PluginScanSummaryService scanSummaryService;

    /**
     * 创建插件安全扫描查询控制器。
     */
    public PluginSecurityScanController(PluginScanSummaryService scanSummaryService,
                                        ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.scanSummaryService = scanSummaryService;
    }

    /**
     * 查询插件版本的扫描状态。
     */
    @GetMapping("/{namespace}/{slug}/versions/{version}/security-scan")
    public ApiResponse<PluginScanSummaryResponse> securityScan(
            @PathVariable String namespace,
            @PathVariable String slug,
            @PathVariable String version,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        Map<Long, NamespaceRole> namespaceRoles = roles != null ? roles : Map.of();
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();
        PluginQueryService.Lookup<PluginScanSummaryResponse> lookup = scanSummaryService.userSummary(
                namespace, slug, version, userId, namespaceRoles, platformRoles);
        if (!lookup.isFound()) {
            throw new DomainNotFoundException("error.notFound");
        }
        return ok("response.success.read", lookup.value());
    }

    /**
     * 获取插件完整扫描报告。
     */
    @GetMapping("/scan-reports/{id}")
    public ApiResponse<PluginScanReportResponse> scanReport(
            @PathVariable Long id,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        Map<Long, NamespaceRole> namespaceRoles = roles != null ? roles : Map.of();
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();
        PluginQueryService.Lookup<PluginScanReportResponse> lookup = scanSummaryService.governanceReport(
                id, userId, namespaceRoles, platformRoles);
        if (lookup.denial() == PluginQueryService.Denial.FORBIDDEN) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (lookup.denial() == PluginQueryService.Denial.NOT_FOUND) {
            throw new DomainNotFoundException("error.notFound");
        }
        return ok("response.success.read", lookup.value());
    }

    /** Version-bound report endpoint, separate from the public scanStatus-only response. */
    @GetMapping("/{namespace}/{slug}/versions/{version}/security-scan/report")
    public ApiResponse<PluginScanReportResponse> versionReport(
            @PathVariable String namespace, @PathVariable String slug, @PathVariable String version,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        Map<Long, NamespaceRole> namespaceRoles = roles != null ? roles : Map.of();
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();
        var lookup = scanSummaryService.managementReport(namespace, slug, version,
                userId, namespaceRoles, platformRoles);
        if (lookup.denial() == PluginQueryService.Denial.FORBIDDEN) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (!lookup.isFound()) throw new DomainNotFoundException("error.notFound");
        return ok("response.success.read", lookup.value());
    }
}
