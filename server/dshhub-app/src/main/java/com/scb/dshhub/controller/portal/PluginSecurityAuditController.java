package com.scb.dshhub.controller.portal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.security.SecurityAudit;
import com.scb.dshhub.domain.security.SecurityAuditAccessPolicy;
import com.scb.dshhub.domain.security.SecurityAuditRepository;
import com.scb.dshhub.domain.security.SecuritySubjectType;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.LifecycleMutationResponse;
import com.scb.dshhub.dto.SecurityAuditResponse;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.SecurityAuditResponses;
import com.scb.dshhub.service.SecurityScanRetryAppService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件版本的扫描审计面，与技能侧 {@code SecurityAuditController} 同形：
 * 一个 {@code GET} 列出版本的全部扫描轮次，一个 {@code POST /retry} 重扫失败轮次。
 *
 * <p>扫描结论只有这一条 HTTP 出口。审核详情不内联证据，市场卡片不展示裁决——
 * "谁能看证据"由 {@link SecurityAuditAccessPolicy} 一处判定。
 */
@RestController
@RequestMapping({
        "/api/v1/plugins/{namespaceSlug}/{slug}/versions/{version}/security-audit",
        "/api/web/plugins/{namespaceSlug}/{slug}/versions/{version}/security-audit"})
public class PluginSecurityAuditController extends BaseApiController {

    private final SecurityAuditRepository audits;
    private final NamespaceRepository namespaces;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final SecurityScanRetryAppService retryAppService;
    private final ObjectMapper objectMapper;

    public PluginSecurityAuditController(SecurityAuditRepository audits,
                                         NamespaceRepository namespaces,
                                         PluginRepository plugins,
                                         PluginVersionRepository versions,
                                         SecurityScanRetryAppService retryAppService,
                                         ApiResponseFactory responseFactory,
                                         ObjectMapper objectMapper) {
        super(responseFactory);
        this.audits = audits;
        this.namespaces = namespaces;
        this.plugins = plugins;
        this.versions = versions;
        this.retryAppService = retryAppService;
        this.objectMapper = objectMapper;
    }

    /**
     * 列出版本的全部扫描轮次（每个扫描器取最新一轮，与技能侧同一查询）。
     *
     * <p>不可见与不存在都收敛成 404：不泄漏"这个版本存在但你没权看"。
     */
    @GetMapping
    public ApiResponse<List<SecurityAuditResponse>> getSecurityAudits(
            @PathVariable String namespaceSlug,
            @PathVariable String slug,
            @PathVariable String version,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        PluginVersion versionRow = resolve(namespaceSlug, slug, version);
        Plugin plugin = plugin(versionRow);
        if (!SecurityAuditAccessPolicy.canRead(plugin.getNamespaceId(), versionRow.getCreatedBy(),
                principal == null ? null : principal.userId(),
                userNsRoles == null ? Set.of() : userNsRoles.keySet(),
                principal == null ? Set.of() : principal.platformRoles())) {
            throw new DomainNotFoundException("error.notFound");
        }
        List<SecurityAudit> rows = audits.findLatestActiveByVersionIdAndSubjectType(
                versionRow.getId(), SecuritySubjectType.PLUGIN_VERSION);
        return ok("security_audit.found", SecurityAuditResponses.of(rows, objectMapper));
    }

    /**
     * 重扫一个失败轮次，复用受理时冻结的制品（与技能侧重扫同一语义）。
     */
    @PostMapping("/retry")
    public ApiResponse<LifecycleMutationResponse> retrySecurityScan(
            @PathVariable String namespaceSlug,
            @PathVariable String slug,
            @PathVariable String version,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            HttpServletRequest request) {
        LifecycleMutationResponse result = retryAppService.retryPlugin(
                namespaceSlug, slug, version,
                principal.userId(), principal.platformRoles(), userNsRoles,
                AuditRequestContext.from(request));
        return ok("security_audit.retry.started", result);
    }

    private PluginVersion resolve(String namespaceSlug, String slug, String version) {
        Namespace namespace = namespaces.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        Plugin plugin = plugins.findByNamespaceIdAndSlug(namespace.getId(), slug)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
        return versions.findByPluginIdAndVersion(plugin.getId(), version)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
    }

    private Plugin plugin(PluginVersion version) {
        return plugins.findById(version.getPluginId())
                .orElseThrow(() -> new DomainNotFoundException("error.notFound"));
    }
}
