package com.iflytek.dshhub.controller;

import com.iflytek.dshhub.auth.device.DeviceAuthService;
import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.domain.audit.AuditDetail;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.MessageResponse;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Browser-side endpoint that lets an authenticated user authorize a pending
 * device code and records the operation in the audit log.
 */
@RestController
@RequestMapping("/api/v1/device")
public class DeviceAuthWebController extends BaseApiController {

    private final DeviceAuthService deviceAuthService;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;

    public DeviceAuthWebController(ApiResponseFactory responseFactory,
                                   DeviceAuthService deviceAuthService,
                                   AuditLogService auditLogService,
                                   RequestIdAccessor requestIdAccessor) {
        super(responseFactory);
        this.deviceAuthService = deviceAuthService;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
    }

    @PostMapping("/authorize")
    public ApiResponse<MessageResponse> authorizeDevice(
        @RequestBody AuthorizeRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal,
        HttpServletRequest httpRequest
    ) {
        deviceAuthService.authorizeDeviceCode(request.userCode(), principal.userId());
        auditLogService.record(
            principal.userId(),
            "DEVICE_AUTHORIZE",
            "DEVICE_CODE",
            null,
            requestIdAccessor.current(),
            httpRequest.getRemoteAddr(),
            httpRequest.getHeader("User-Agent"),
            AuditDetail.of("userCode", request.userCode())
        );
        return ok("response.success.updated", new MessageResponse("Device authorized successfully"));
    }

    public record AuthorizeRequest(String userCode) {}
}
