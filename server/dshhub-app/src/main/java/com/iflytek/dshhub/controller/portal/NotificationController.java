package com.iflytek.dshhub.controller.portal;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.dto.*;
import com.iflytek.dshhub.notification.domain.Notification;
import com.iflytek.dshhub.notification.domain.NotificationCategory;
import com.iflytek.dshhub.notification.service.NotificationService;
import java.util.Collections;
import java.util.Map;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/**
 * 站内通知控制器。
 */
@RestController
@Validated
@RequestMapping({"/api/v1/notifications", "/api/web/notifications"})
public class NotificationController extends BaseApiController {

    private final NotificationService notificationService;
    private final ObjectMapper objectMapper;

    /**
     * 创建站内通知控制器。
     */
    public NotificationController(NotificationService notificationService,
                                  ObjectMapper objectMapper,
                                  ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.notificationService = notificationService;
        this.objectMapper = objectMapper;
    }

    /**
     * 查询通知。
     */
    @GetMapping
    public ApiResponse<PageResponse<NotificationResponse>> list(
            @RequestAttribute("userId") String userId,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        NotificationCategory cat = parseCategory(category);
        Page<Notification> result = notificationService.list(
                userId, cat, PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt")));
        Page<NotificationResponse> mapped = result.map(this::toResponse);
        return ok("response.success.read", PageResponse.from(mapped));
    }

    /**
     * 统计未读通知。
     */
    @GetMapping("/unread-count")
    public ApiResponse<Map<String, Long>> unreadCount(@RequestAttribute("userId") String userId) {
        long count = notificationService.getUnreadCount(userId);
        return ok("response.success.read", Map.of("count", count));
    }

    /**
     * 标记通知已读。
     */
    @PutMapping("/{id}/read")
    public ApiResponse<Void> markRead(@PathVariable Long id,
                                      @RequestAttribute("userId") String userId) {
        notificationService.markRead(id, userId);
        return ok("response.success.updated", null);
    }

    /**
     * 标记全部通知已读。
     */
    @PutMapping("/read-all")
    public ApiResponse<Map<String, Integer>> markAllRead(@RequestAttribute("userId") String userId) {
        int updated = notificationService.markAllRead(userId);
        return ok("response.success.updated", Map.of("updated", updated));
    }

    /**
     * 删除已读通知。
     */
    @DeleteMapping("/{id}")
    public ApiResponse<Void> deleteRead(@PathVariable Long id,
                                        @RequestAttribute("userId") String userId) {
        notificationService.deleteRead(id, userId);
        return ok("response.success.deleted", null);
    }

    /**
     * 转换通知响应。
     */
    private NotificationResponse toResponse(Notification n) {
        NotificationTarget target = resolveTarget(n);
        return new NotificationResponse(
                n.getId(),
                n.getCategory().name(),
                n.getEventType(),
                n.getTitle(),
                n.getBodyJson(),
                n.getEntityType(),
                n.getEntityId(),
                n.getStatus().name(),
                n.getCreatedAt() != null ? n.getCreatedAt().toString() : null,
                n.getReadAt() != null ? n.getReadAt().toString() : null,
                target.targetType(),
                target.targetId(),
                target.targetRoute()
        );
    }

    /**
     * 解析通知跳转目标。
     */
    private NotificationTarget resolveTarget(Notification notification) {
        String eventType = notification.getEventType();
        String entityType = notification.getEntityType();
        Long entityId = notification.getEntityId();
        Map<String, Object> body = parseBody(notification.getBodyJson());
        String namespace = body.get("namespace") instanceof String value ? value : null;
        String slug = body.get("slug") instanceof String value ? value : null;

        if ("SUITE_REVIEW_APPROVED".equals(eventType) || "SUITE_REVIEW_REJECTED".equals(eventType)) {
            return new NotificationTarget("REVIEW", entityId, "/dashboard/review-progress");
        }
        if (("REVIEW_SUBMITTED".equals(eventType) || "SUITE_REVIEW_SUBMITTED".equals(eventType))
                && entityId != null) {
            return new NotificationTarget("REVIEW", entityId, "/dashboard/reviews/" + entityId);
        }
        if ("PROFILE_REVIEW_SUBMITTED".equals(eventType) && entityId != null) {
            return new NotificationTarget("PROFILE_REVIEW", entityId, "/dashboard/reviews?type=profile");
        }
        if ("PROMOTION_SUBMITTED".equals(eventType)) {
            return new NotificationTarget("PROMOTION", entityId, "/dashboard/promotions");
        }
        if ("REPORT_SUBMITTED".equals(eventType)) {
            return new NotificationTarget("REPORT", entityId, "/dashboard/reports");
        }
        if (namespace != null && slug != null && ("SKILL".equals(entityType) || notification.getCategory() == NotificationCategory.PUBLISH)) {
            return new NotificationTarget("SKILL", entityId, "/space/" + namespace + "/" + slug);
        }
        return new NotificationTarget(entityType, entityId, "/dashboard/notifications");
    }

    /**
     * 解析通知内容。
     */
    private Map<String, Object> parseBody(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            return objectMapper.readValue(bodyJson, new TypeReference<>() {});
        } catch (Exception ex) {
            return Collections.emptyMap();
        }
    }

    /**
     * 解析通知类别。
     */
    private NotificationCategory parseCategory(String category) {
        if (category == null || category.isBlank()) {
            return null;
        }
        try {
            return NotificationCategory.valueOf(category);
        } catch (IllegalArgumentException ex) {
            throw new DomainBadRequestException("error.notification.category.invalid", category);
        }
    }

    private record NotificationTarget(String targetType, Long targetId, String targetRoute) {}
}
