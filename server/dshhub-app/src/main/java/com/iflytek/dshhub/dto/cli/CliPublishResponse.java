package com.iflytek.dshhub.dto.cli;

public record CliPublishResponse(
        String namespace,
        String slug,
        String version,
        String visibility
) {}
