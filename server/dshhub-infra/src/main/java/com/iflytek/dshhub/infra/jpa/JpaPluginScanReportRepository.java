package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.plugin.PluginScanReport;
import com.iflytek.dshhub.domain.plugin.PluginScanReportRepository;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * {@code plugin_scan_report} 的 JPA 适配器：一次尝试一行、永不覆盖
 * （{@code uq_plugin_scan_report_attempt} 保证同一提交的同一次尝试只有一行）。
 */
@Repository
public interface JpaPluginScanReportRepository
        extends JpaRepository<PluginScanReport, Long>, PluginScanReportRepository {

    @Override
    @Query("select r from PluginScanReport r where r.pluginSubmissionId = :submissionId "
            + "and r.attemptNo = :attemptNo")
    Optional<PluginScanReport> findBySubmissionIdAndAttempt(
            @Param("submissionId") Long submissionId, @Param("attemptNo") int attemptNo);
}
