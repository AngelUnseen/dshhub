package com.iflytek.dshhub.domain.plugin;

import java.util.Optional;

/** 不可变扫描记录的持久化契约。 */
public interface PluginScanReportRepository {

    Optional<PluginScanReport> findById(Long id);

    Optional<PluginScanReport> findBySubmissionIdAndAttempt(Long submissionId, int attemptNo);

    PluginScanReport save(PluginScanReport report);
}
