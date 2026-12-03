package com.scb.dshhub.notification.email.delivery;

import com.scb.dshhub.notification.domain.NotificationCategory;
import java.time.Instant;
public record NotificationEmailItem(long id, long deliveryId, String recipientId, String eventKey,
        NotificationCategory category, String eventType, Long skillId, Long entityId, Instant occurredAt,
        Instant enqueuedAt, String status) {}
