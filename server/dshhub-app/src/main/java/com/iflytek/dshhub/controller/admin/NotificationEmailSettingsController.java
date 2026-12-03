package com.iflytek.dshhub.controller.admin;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.*;
import com.iflytek.dshhub.notification.email.NotificationEmailPolicy;
import com.iflytek.dshhub.service.NotificationEmailSettingsService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 通知邮件设置控制器。
 */
@RestController
@RequestMapping("/api/v1/admin/system-config/notification/email")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class NotificationEmailSettingsController extends BaseApiController {
    private final NotificationEmailSettingsService settings;
    /**
     * 创建通知邮件设置控制器。
     */
    public NotificationEmailSettingsController(
            NotificationEmailSettingsService settings, ApiResponseFactory responses) {
        super(responses);
        this.settings = settings;
    }
    /**
     * 获取当前通知邮件设置。
     */
    @GetMapping
    public ApiResponse<NotificationEmailSettingsResponse> current() {
        return ok("response.success.read", response(settings.current()));
    }
    /**
     * 更新通知邮件设置。
     */
    @PutMapping
    public ApiResponse<NotificationEmailSettingsResponse> update(@AuthenticationPrincipal PlatformPrincipal principal,
            @RequestBody NotificationEmailSettingsUpdateRequest request) {
        return ok("response.success.updated",
                response(settings.update(request.enabled(), request.digestWindowMinutes(), request.publicBaseUrl(),
                        request.version(), principal.userId())));
    }
    /**
     * 转换邮件设置响应。
     */
    private NotificationEmailSettingsResponse response(NotificationEmailPolicy policy) {
        return new NotificationEmailSettingsResponse(policy.enabled(), policy.digestWindowMinutes(),
                policy.publicBaseUrl(), policy.version(), settings.smtpConfigured());
    }
}
