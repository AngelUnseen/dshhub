package com.scb.dshhub.search;

import java.util.List;

/**
 * Compact search response containing matching resource identifiers and pagination metadata.
 */
public record SearchResult(
        List<Long> ids,
        long total,
        int page,
        int size
) {}
