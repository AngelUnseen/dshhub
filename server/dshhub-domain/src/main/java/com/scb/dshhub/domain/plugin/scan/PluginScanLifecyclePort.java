package com.scb.dshhub.domain.plugin.scan;

import com.scb.dshhub.domain.security.SecurityScanResponse;

/**
 * Plugin-side completion of one scan round. The shared {@code SecurityScanService} owns the audit
 * row and round fencing; this port owns the version transition, report mirror and follow-up work
 * (review queue, internal publication).
 */
public interface PluginScanLifecyclePort {

    void completeScan(Long versionId, SecurityScanResponse response);

    void failScan(Long versionId, String failureReason);
}
