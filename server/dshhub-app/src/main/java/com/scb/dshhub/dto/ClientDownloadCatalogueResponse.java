package com.scb.dshhub.dto;

import java.util.List;

/**
 * Public catalogue: platforms in display order, each with exactly one live package.
 * Platforms without a live package are omitted — the landing dropdown never shows dead entries.
 */
public record ClientDownloadCatalogueResponse(
        List<ClientPlatformDownloadResponse> downloads
) {
}
