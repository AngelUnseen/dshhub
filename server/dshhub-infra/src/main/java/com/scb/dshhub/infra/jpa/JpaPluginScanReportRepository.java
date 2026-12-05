package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * {@code plugin_scan_report} 的 JPA 适配器：一次尝试一行、永不覆盖
 * （{@code uq_plugin_scan_report_attempt} 保证同一提交的同一次尝试只有一行）。
 *
 * <p>按版本取"最近一次成功报告"用 {@code createdAt DESC, id DESC} 双键排序：
 * 只按 {@code createdAt} 排序时，同一毫秒内的两条成功报告（重扫恰好落在同一时间片）
 * 的先后是不确定的，接上 {@code id} 才有稳定的"最近一次"。
 */
@Repository
public interface JpaPluginScanReportRepository
        extends JpaRepository<PluginScanReport, Long>, PluginScanReportRepository {

    @Override
    @Query("select r from PluginScanReport r where r.pluginSubmissionId = :submissionId "
            + "and r.attemptNo = :attemptNo")
    Optional<PluginScanReport> findBySubmissionIdAndAttempt(
            @Param("submissionId") Long submissionId, @Param("attemptNo") int attemptNo);

    /**
     * 该版本全部成功报告，按"最近一次"在前排序。
     *
     * <p>JPQL 不支持 {@code LIMIT}，因此这里返回列表、由默认方法取首条；
     * 版本维度的成功报告通常只有 1–2 条（每次重扫新增一行），不构成性能问题。
     */
    @Query("select r from PluginScanReport r where r.pluginVersionId = :versionId "
            + "and r.status = 'SUCCESS' order by r.createdAt desc, r.id desc")
    List<PluginScanReport> findSucceededByVersionId(@Param("versionId") Long versionId);

    @Override
    default Optional<PluginScanReport> findLatestSucceededByVersionId(Long versionId) {
        if (versionId == null) {
            return Optional.empty();
        }
        return findSucceededByVersionId(versionId).stream().findFirst();
    }

    @Override
    @Query("""
            select r from PluginScanReport r where r.pluginVersionId in :versionIds and r.status = 'SUCCESS'
            and not exists (select newer.id from PluginScanReport newer
                where newer.pluginVersionId = r.pluginVersionId and newer.status = 'SUCCESS'
                and (newer.createdAt > r.createdAt or (newer.createdAt = r.createdAt and newer.id > r.id)))
            """)
    List<PluginScanReport> findLatestSucceededByVersionIdIn(@Param("versionIds") List<Long> versionIds);

    @Override
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update PluginScanReport r set r.pluginVersionId = null where r.pluginVersionId = :versionId")
    void detachVersion(@Param("versionId") Long versionId);
}
