package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.*;
import com.iflytek.dshhub.service.notificationemail.NotificationEmailDeliveryQueryService;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
/**
 * 通知邮件投递详情控制器。
 */
@RestController
@RequestMapping({"/api/v1/notification-email-deliveries", "/api/web/notification-email-deliveries"})
public class NotificationEmailDeliveryController extends BaseApiController {
    private final NotificationEmailDeliveryQueryService service;
    /**
     * 创建通知邮件投递详情控制器。
     */
    public NotificationEmailDeliveryController(
            NotificationEmailDeliveryQueryService service, ApiResponseFactory factory) {
        super(factory);
        this.service = service;
    }
    /**
     * 获取通知邮件投递详情。
     */
    @GetMapping("/{id}")
    public ApiResponse<NotificationEmailDeliveryDetailResponse> detail(@PathVariable long id,
            @RequestAttribute("userId") String userId,
            @RequestParam(required = false) @Pattern(regexp = "[0-9]{1,19}") String cursor,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ok("response.success.read", service.detail(id, userId, cursor, size));
    }
}
