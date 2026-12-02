package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.plugin.PluginRescanService;
import com.iflytek.dshhub.service.plugin.PluginScanGovernanceService;
import com.iflytek.dshhub.service.plugin.PluginScanGovernanceService.WaiverResult;
import com.iflytek.dshhub.service.plugin.PluginScanGovernanceService.ScanGovernanceSummary;
import java.util.List;
import org.springframework.http.HttpHeaders;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/plugins")
public class PluginScanGovernanceController {
    private final PluginScanGovernanceService governance;
    private final PluginRescanService rescans;
    private final ApiResponseFactory responses;

    public PluginScanGovernanceController(PluginScanGovernanceService governance, PluginRescanService rescans,
                                          ApiResponseFactory responses) {
        this.governance = governance;
        this.rescans = rescans;
        this.responses = responses;
    }

    public record WaiverRequest(@NotNull Boolean waived, @NotBlank @Size(min = 4, max = 1000) String reason) {}

    @GetMapping("/scan-governance")
    public ResponseEntity<ApiResponse<List<ScanGovernanceSummary>>> latestRedScans(
            @RequestParam(required = false) Long beforeReportId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(responses.ok("response.success.read",
                        governance.latestRed(PluginLifecycleController.actor(principal, null), beforeReportId)));
    }

    @GetMapping("/submissions/scan-governance")
    public ResponseEntity<ApiResponse<List<ScanGovernanceSummary>>> ownRedScans(
            @RequestParam(required = false) Long beforeReportId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        var actor = PluginLifecycleController.actor(principal, null);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(responses.ok("response.success.read", governance.ownRed(actor.identity().id(), beforeReportId)));
    }

    @GetMapping("/submissions/{id}/scan-governance")
    public ResponseEntity<ApiResponse<ScanGovernanceSummary>> submissionScanGovernance(
            @PathVariable long id, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        var actor = PluginLifecycleController.actor(principal, roles);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(responses.ok("response.success.read", governance.summary(id, actor.identity().id(),
                        PluginActorProjections.memberNamespaceIds(roles), PluginActorProjections.platformRoles(principal))));
    }

    @ExceptionHandler(PluginRescanService.RescanLimitExceeded.class)
    public ResponseEntity<ApiResponse<Void>> rescanLimitExceeded() {
        return ResponseEntity.status(429).body(responses.error(429, "error.rateLimit.exceeded"));
    }

    @PostMapping("/scan-reports/{id}/waiver")
    public ApiResponse<WaiverResult> waiver(@PathVariable long id, @Valid @RequestBody WaiverRequest body,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        return responses.ok("response.success.updated", governance.changeWaiver(id, body.waived(),
                body.reason().strip(), PluginLifecycleController.actor(principal, roles),
                AuditRequestContext.from(request)));
    }

    @PostMapping("/{namespace}/{slug}/versions/{version}/rescan")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "202", description = "Rescan queued", useReturnTypeSchema = true)
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "429", description = "Hourly version rescan limit reached", useReturnTypeSchema = true)
    public ResponseEntity<ApiResponse<Void>> rescan(@PathVariable String namespace, @PathVariable String slug,
            @PathVariable String version, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        rescans.request(namespace, slug, version, PluginLifecycleController.actor(principal, roles),
                AuditRequestContext.from(request));
        return ResponseEntity.accepted().body(responses.ok("response.success.updated", null));
    }
}
