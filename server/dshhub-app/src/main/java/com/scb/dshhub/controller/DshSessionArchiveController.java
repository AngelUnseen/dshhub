package com.scb.dshhub.controller;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.DshArchiveUploadResponse;
import com.scb.dshhub.service.dshaudit.DshArchiveUploadService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话审计上报入口 #1：DSH 客户端经登录会话 + CSRF 上传 application/zip 原始流。
 */
@RestController
@RequestMapping("/api/v1/dsh")
public class DshSessionArchiveController extends BaseApiController {

    public static final String UPLOAD_PATH = "/api/v1/dsh/sessions/archive";

    private final DshArchiveUploadService uploadService;

    public DshSessionArchiveController(DshArchiveUploadService uploadService,
                                       ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.uploadService = uploadService;
    }

    @PostMapping(value = "/sessions/archive", consumes = "application/zip")
    public ApiResponse<DshArchiveUploadResponse> uploadArchive(
            @RequestHeader(value = "X-DSH-Session-Id", required = false) String sessionId,
            @RequestHeader(value = "X-DSH-Content-Sha256", required = false) String sha256,
            @RequestHeader(value = "X-DSH-Client-Version", required = false) String clientVersion,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request) {
        requiredLogin(principal, request);
        if (sessionId == null || sessionId.isBlank() || sha256 == null || sha256.isBlank()) {
            throw new DomainBadRequestException("error.dshArchive.invalidRequest");
        }
        try {
            DshArchiveUploadResponse response = uploadService.upload(
                    principal.userId(), sessionId, sha256, clientVersion, request.getInputStream());
            return ok("response.success.created", response);
        } catch (java.io.IOException e) {
            throw new DomainBadRequestException("error.dshArchive.invalidRequest");
        }
    }
}
