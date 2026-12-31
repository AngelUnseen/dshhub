package com.scb.dshhub.dto.dshaudit;

import java.util.List;

public record DshSessionListResponse(
        List<DshSessionSummaryResponse> items,
        long total,
        int page,
        int size,
        DshSessionListStatsResponse stats
) {}
