package com.scb.dshhub.dto;

/** A platform as the landing dropdown and the backstage list render it. */
public record ClientPlatformResponse(
        String id,
        String label,
        String requirement,
        int sortOrder
) {
}
