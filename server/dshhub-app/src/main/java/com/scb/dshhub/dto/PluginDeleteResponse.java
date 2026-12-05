package com.scb.dshhub.dto;

public record PluginDeleteResponse(
        Long pluginId,
        String namespace,
        String slug,
        boolean deleted
) {
}
