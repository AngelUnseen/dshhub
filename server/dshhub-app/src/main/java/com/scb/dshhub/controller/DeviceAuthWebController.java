package com.scb.dshhub.controller;

import com.scb.dshhub.auth.device.DeviceAuthService;
import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.MessageResponse;
import com.scb.dshhub.observability.RequestIdAccessor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 浏览器设备授权控制器。
 */
@RestController
@RequestMapping("/api/v1/device")
public class DeviceAuthWebController extends BaseApiController {

    private final DeviceAuthService deviceAuthService;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;

    /**
     * 创建浏览器设备授权控制器。
     */
    public DeviceAuthWebController(ApiResponseFactory responseFactory,
                                   DeviceAuthService deviceAuthService,
                                   AuditLogService auditLogService,
                                   RequestIdAccessor requestIdAccessor) {
        super(responseFactory);
        this.deviceAuthService = deviceAuthService;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
    }

    /**
     * 授权设备登录。
     */
    @PostMapping("/authorize")
    public ApiResponse<MessageResponse> authorizeDevice(
        @RequestBody AuthorizeRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal,
        HttpServletRequest httpRequest
    ) {
        deviceAuthService.authorizeDeviceCode(request.userCode(), principal.userId());
        auditLogService.record(
            principal.userId(),
            AuditAction.DEVICE_AUTHORIZE,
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
