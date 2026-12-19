package com.scb.dshhub.domain.security;

import java.util.Map;

public record SecurityScanRequest(
        String scanId,
        Long versionId,
        String packagePath,
        Map<String, String> scanOptions
) {
}
