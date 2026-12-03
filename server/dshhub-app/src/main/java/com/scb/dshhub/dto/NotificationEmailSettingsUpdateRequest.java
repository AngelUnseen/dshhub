package com.scb.dshhub.dto;
public record NotificationEmailSettingsUpdateRequest(
        boolean enabled, int digestWindowMinutes, String publicBaseUrl, long version) {}
