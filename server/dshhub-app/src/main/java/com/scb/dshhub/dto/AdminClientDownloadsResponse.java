package com.scb.dshhub.dto;

import java.util.List;

/** Backstage overview: every platform plus every package, live and retired. */
public record AdminClientDownloadsResponse(
        List<ClientPlatformResponse> platforms,
        List<ClientReleaseResponse> releases
) {
}
