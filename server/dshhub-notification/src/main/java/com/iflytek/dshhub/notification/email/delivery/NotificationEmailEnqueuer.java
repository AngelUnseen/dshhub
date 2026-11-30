package com.iflytek.dshhub.notification.email.delivery;
public interface NotificationEmailEnqueuer {
    void enqueue(NotificationEmailCommand command);
}
