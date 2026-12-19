package com.scb.dshhub.notification.email.delivery;
public interface NotificationEmailEnqueuer {
    void enqueue(NotificationEmailCommand command);
}
