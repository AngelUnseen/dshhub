package com.scb.dshhub.dto;

import java.time.Instant;

public record AvatarReviewSettingsResponse(boolean machineEnabled, boolean manualEnabled,
                                           long version, Instant updatedAt) {}
