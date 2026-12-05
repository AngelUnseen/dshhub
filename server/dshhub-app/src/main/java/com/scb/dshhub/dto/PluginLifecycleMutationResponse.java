package com.scb.dshhub.dto;

public record PluginLifecycleMutationResponse(
        Long pluginId,
        Long versionId,
        String action,
        String status
) {}
