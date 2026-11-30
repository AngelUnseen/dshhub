package com.iflytek.dshhub.dto;

public record AdminNamespaceListStatsResponse(
        long total,
        long active,
        long frozen,
        long archived
) {}
