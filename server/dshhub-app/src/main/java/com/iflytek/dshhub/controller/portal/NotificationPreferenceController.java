package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.dto.*;
import com.iflytek.dshhub.notification.domain.NotificationCategory;
import com.iflytek.dshhub.notification.domain.NotificationChannel;
import com.iflytek.dshhub.notification.service.NotificationPreferenceService;
import com.iflytek.dshhub.notification.service.NotificationPreferenceService.PreferenceCommand;
import com.iflytek.dshhub.notification.service.NotificationPreferenceService.PreferenceView;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 通知偏好设置控制器。
 */
@RestController
@Validated
@RequestMapping({"/api/v1/notification-preferences", "/api/web/notification-preferences"})
public class NotificationPreferenceController extends BaseApiController {

    private final NotificationPreferenceService preferenceService;

    /**
     * 创建通知偏好设置控制器。
     */
    public NotificationPreferenceController(NotificationPreferenceService preferenceService,
                                            ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.preferenceService = preferenceService;
    }

    /**
     * 获取通知偏好。
     */
    @GetMapping
    public ApiResponse<List<NotificationPreferenceResponse>> getPreferences(
            @RequestAttribute("userId") String userId) {
        List<NotificationPreferenceResponse> prefs = preferenceService.getPreferences(userId).stream()
                .map(this::toResponse)
                .toList();
        return ok("response.success.read", prefs);
    }

    /**
     * 更新通知偏好。
     */
    @PutMapping
    public ApiResponse<List<NotificationPreferenceResponse>> updatePreferences(
            @RequestAttribute("userId") String userId,
            @RequestBody NotificationPreferenceUpdateRequest request) {
        if (request == null || request.preferences() == null) {
            throw new DomainBadRequestException("error.notification.preference.request.invalid");
        }
        List<PreferenceCommand> commands = request.preferences().stream()
                .map(item -> new PreferenceCommand(
                        parseCategory(item.category()),
                        parseChannel(item.channel()),
                        item.enabled()
                ))
                .toList();
        preferenceService.updatePreferences(userId, commands);
        List<NotificationPreferenceResponse> prefs = preferenceService.getPreferences(userId).stream()
                .map(this::toResponse)
                .toList();
        return ok("response.success.updated", prefs);
    }

    /**
     * 解析通知类别。
     */
    private NotificationCategory parseCategory(String category) {
        try {
            return NotificationCategory.valueOf(category);
        } catch (Exception ex) {
            throw new DomainBadRequestException("error.notification.preference.category.invalid", category);
        }
    }

    /**
     * 解析通知渠道。
     */
    private NotificationChannel parseChannel(String channel) {
        try {
            return NotificationChannel.valueOf(channel);
        } catch (Exception ex) {
            throw new DomainBadRequestException("error.notification.preference.channel.invalid", channel);
        }
    }

    /**
     * 转换通知偏好响应。
     */
    private NotificationPreferenceResponse toResponse(PreferenceView pv) {
        return new NotificationPreferenceResponse(
                pv.category().name(),
                pv.channel().name(),
                pv.enabled()
        );
    }
}
