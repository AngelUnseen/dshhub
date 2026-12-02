package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.plugin.PluginVersion;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** {@code plugin_version} 的 JPA 适配器；唯一性由 {@code uq_plugin_version} 兜底。 */
@Repository
public interface JpaPluginVersionRepository
        extends JpaRepository<PluginVersion, Long>, PluginVersionRepository {

    @Override
    @Query("select v from PluginVersion v where v.pluginId = :pluginId and v.version = :version")
    Optional<PluginVersion> findByPluginIdAndVersion(@Param("pluginId") Long pluginId,
                                                     @Param("version") String version);

    @Override
    @Query("select v from PluginVersion v where v.pluginId = :pluginId order by v.id desc")
    List<PluginVersion> findByPluginId(@Param("pluginId") Long pluginId);

    /**
     * 批量取已上架版本，按上架时间倒序（索引 {@code versions[]} 与详情页历史都用它）。
     *
     * <p>过滤条件只有 {@code status = LISTED}：{@code YANKED} 天然被排除，
     * 因此"不返回"就等价于"不可安装"，调用方不需要再判一次状态（避免第二处判定）。
     */
    @Override
    @Query("select v from PluginVersion v where v.pluginId in :pluginIds"
            + " and v.status = com.iflytek.dshhub.domain.plugin.PluginVersionStatus.LISTED"
            + " order by v.publishTimestamp desc, v.id desc")
    List<PluginVersion> findListedByPluginIdIn(@Param("pluginIds") List<Long> pluginIds);

    /**
     * 代发队列（design §4.6，tasks.md T13）：worker 的出队谓词。
     *
     * <p>{@code APPROVED} 是唯一的持久化排队态——约束
     * {@code ck_plugin_version_publish_retry_coherence} 禁止 {@code PUBLISHING} 行携带
     * {@code next_attempt_at}，因此可重试失败一律以 {@code APPROVED} + 退避时间落库，
     * {@code PUBLISHING} 只在处理轮次内部存在。{@code SCAN_PASSED} 分支只接住
     * "免审失败退回 + 手动重试"的行（新扫描通过的行不带 {@code next_attempt_at}）。
     */
    @Override
    @Query(value = """
            select * from plugin_version
            where next_attempt_at <= :now
              and (scan_verdict is distinct from 'red' or scan_waived)
              and submission_source in ('zip', 'folder')
              and (status = 'APPROVED'
                   or (status = 'SCAN_PASSED' and next_attempt_at is not null))
            order by next_attempt_at asc, id asc
            limit :limit
            """, nativeQuery = true)
    List<PluginVersion> findPublishQueued(@Param("now") Instant now, @Param("limit") int limit);

    /** 「我的插件」失败态投影：待上架的上传型来源版本（{@code npm/git} 审核通过即上架，不出现）。 */
    @Override
    @Query("select v from PluginVersion v where v.pluginId in :pluginIds"
            + " and v.submissionSource in ('zip', 'folder')"
            + " and v.status in (com.iflytek.dshhub.domain.plugin.PluginVersionStatus.APPROVED,"
            + " com.iflytek.dshhub.domain.plugin.PluginVersionStatus.SCAN_PASSED)"
            + " order by v.id desc")
    List<PluginVersion> findAwaitingPublicationByPluginIdIn(@Param("pluginIds") List<Long> pluginIds);
}
