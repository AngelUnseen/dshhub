package com.iflytek.dshhub.controller.admin;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.plugin.PluginRescanService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize("hasRole('SUPER_ADMIN')")
@RequestMapping("/api/v1/admin/plugins")
public class PluginScanBackfillController {
    private final PluginRescanService rescans;
    private final ApiResponseFactory responses;

    public PluginScanBackfillController(PluginRescanService rescans, ApiResponseFactory responses) {
        this.rescans = rescans;
        this.responses = responses;
    }

    public record BackfillRequest(@NotBlank @Size(max = 128)
                                  @Pattern(regexp = "[a-zA-Z0-9.@_+:-]+") String targetToolVersion) {}
    public record BackfillAccepted(int queued) {}

    @PostMapping("/scan-backfill")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public ResponseEntity<ApiResponse<BackfillAccepted>> scanBackfill(
            @Valid @RequestBody BackfillRequest body, @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request) {
        int queued = rescans.startUpgrade(body.targetToolVersion(), principal.userId(), AuditRequestContext.from(request));
        return ResponseEntity.accepted().body(responses.ok("response.success.updated", new BackfillAccepted(queued)));
    }
}
