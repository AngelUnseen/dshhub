package com.scb.dshhub.controller.portal;

import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.dto.*;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.NotificationEmailContactService;
import java.util.List;
import org.springframework.web.bind.annotation.*;

/**
 * 通知邮件地址与偏好控制器。
 */
@RestController
@RequestMapping({"/api/v1", "/api/web"})
public class NotificationEmailController extends BaseApiController {
    private final NotificationEmailContactService service;
    private final com.scb.dshhub.ratelimit.RateLimiter limiter;
    private final com.scb.dshhub.ratelimit.ClientIpResolver ips;
    /**
     * 创建通知邮件地址与偏好控制器。
     */
    public NotificationEmailController(NotificationEmailContactService service, ApiResponseFactory responses,
            com.scb.dshhub.ratelimit.RateLimiter limiter, com.scb.dshhub.ratelimit.ClientIpResolver ips) {
        super(responses);
        this.service = service;
        this.limiter = limiter;
        this.ips = ips;
    }
    public record CodeRequest(String locale) {}
    public record VerifyRequest(String code) {}
    /**
     * 获取通知邮件地址。
     */
    @GetMapping("/notification-email-contact")
    public ApiResponse<NotificationEmailContactResponse> contact(@RequestAttribute("userId") String userId) {
        return ok("response.success.read", service.status(userId));
    }
    /**
     * 申请邮件验证码。
     */
    @PostMapping("/notification-email-contact/verification-code")
    @RateLimit(category = "notification-email-code", authenticated = 10, anonymous = 0, windowSeconds = 3600)
    public ApiResponse<NotificationEmailContactResponse> requestCode(@RequestAttribute("userId") String userId,
            @RequestBody CodeRequest request, jakarta.servlet.http.HttpServletRequest http) {
        if (!limiter.tryAcquire("ratelimit:notification-email-code:source:" + ips.resolve(http), 30, 3600))
            throw new com.scb.dshhub.auth.exception.AuthFlowException(
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "error.rateLimit.exceeded");
        return ok("response.success.updated", service.requestCode(userId, request == null ? null : request.locale()));
    }
    /**
     * 验证通知邮件地址。
     */
    @PostMapping("/notification-email-contact/verify")
    @RateLimit(category = "notification-email-verify", authenticated = 20, anonymous = 0, windowSeconds = 300)
    public ApiResponse<NotificationEmailContactResponse> verify(
            @RequestAttribute("userId") String userId, @RequestBody VerifyRequest request) {
        return ok("response.success.updated", service.verify(userId, request == null ? null : request.code()));
    }
    /**
     * 查询邮件通知偏好。
     */
    @GetMapping("/notification-email-preferences")
    public ApiResponse<List<NotificationEmailPreferenceResponse>> preferences(
            @RequestAttribute("userId") String userId) {
        return ok("response.success.read", service.preferences(userId));
    }
    /**
     * 更新邮件通知偏好。
     */
    @PutMapping("/notification-email-preferences")
    public ApiResponse<List<NotificationEmailPreferenceResponse>> preferences(
            @RequestAttribute("userId") String userId, @RequestBody NotificationEmailPreferenceUpdateRequest request) {
        return ok("response.success.updated", service.updatePreferences(userId, request));
    }
}
