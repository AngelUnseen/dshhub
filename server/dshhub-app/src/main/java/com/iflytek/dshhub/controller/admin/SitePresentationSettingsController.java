package com.iflytek.dshhub.controller.admin;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.SitePresentationAssetResponse;
import com.iflytek.dshhub.dto.SitePresentationResponse;
import com.iflytek.dshhub.dto.SitePresentationUpdateRequest;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.SitePresentationAssetService;
import com.iflytek.dshhub.service.SitePresentationService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 站点展示设置控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/system-config/presentation")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class SitePresentationSettingsController extends BaseApiController {
    private final SitePresentationService service;
    private final SitePresentationAssetService assets;

    /**
     * 创建站点展示设置控制器。
     */
    public SitePresentationSettingsController(SitePresentationService service, SitePresentationAssetService assets,
                                              ApiResponseFactory responses) {
        super(responses);
        this.service = service;
        this.assets = assets;
    }

    /**
     * 查询站点展示设置。
     */
    @GetMapping
    @Operation(summary = "Read managed site presentation settings")
    public ApiResponse<SitePresentationResponse> current() { return ok("response.success.read", service.current()); }

    /**
     * 更新站点展示设置。
     */
    @PutMapping
    @Operation(summary = "Update site presentation settings")
    public ApiResponse<SitePresentationResponse> update(@Valid @RequestBody SitePresentationUpdateRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal, HttpServletRequest httpRequest) {
        return ok("response.success.updated", service.update(request, principal.userId(),
                AuditRequestContext.from(httpRequest)));
    }

    /**
     * 上传站点展示资源。
     */
    @PostMapping(value = "/assets", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a public branding image (PNG or JPEG, up to 2 MiB and 1024 pixels per side)")
    public ApiResponse<SitePresentationAssetResponse> upload(@RequestParam("file") MultipartFile file) {
        return ok("response.success.updated", assets.upload(file));
    }
}
