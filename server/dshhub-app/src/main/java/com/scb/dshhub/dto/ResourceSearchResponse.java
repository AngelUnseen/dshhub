package com.scb.dshhub.dto;

import java.util.List;

public record ResourceSearchResponse(
        List<ResourceSummaryResponse> items,
        long total,
        int page,
        int size
) {
}
