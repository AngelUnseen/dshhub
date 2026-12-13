package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import jakarta.persistence.LockModeType;

/** {@code plugin_version} 的 JPA 适配器；唯一性由 {@code uq_plugin_version} 兜底。 */
@Repository
public interface JpaPluginVersionRepository
        extends JpaRepository<PluginVersion, Long>, PluginVersionRepository {

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from PluginVersion v where v.id = :id")
    Optional<PluginVersion> findByIdForUpdate(@Param("id") Long id);

    @Override
    @Query(value = """
            select * from plugin_version
            where (status = 'DRAFT'
                    or status = 'SCAN_FAILED' and scan_next_attempt_at <= :now
                    or status = 'SCANNING' and scan_lease_until <= :now)
            order by id asc
            limit :limit
            for update skip locked
            """, nativeQuery = true)
    List<PluginVersion> findDispatchableScans(@Param("now") Instant now, @Param("limit") int limit);

    @Override
    @Query("select v from PluginVersion v where v.pluginId = :pluginId and v.version = :version")
    Optional<PluginVersion> findByPluginIdAndVersion(@Param("pluginId") Long pluginId,
                                                     @Param("version") String version);

    @Override
    @Query("select v from PluginVersion v where v.pluginId = :pluginId order by v.id desc")
    List<PluginVersion> findByPluginId(@Param("pluginId") Long pluginId);

    @Override
    @Query("select v from PluginVersion v where v.pluginId in :pluginIds order by v.id desc")
    List<PluginVersion> findByPluginIdIn(@Param("pluginIds") List<Long> pluginIds);

    @Override
    @Query("select v from PluginVersion v where v.pluginId = :pluginId and v.status = :status"
            + " order by v.publishedAt desc, v.id desc")
    List<PluginVersion> findByPluginIdAndStatus(@Param("pluginId") Long pluginId,
                                                @Param("status") PluginVersionStatus status);

    /**
     * 批量取已上架版本，按上架时间倒序（索引 {@code versions[]} 与详情页历史都用它）。
     *
     * <p>过滤条件只有 {@code status = PUBLISHED}：{@code YANKED} 天然被排除，
     * 因此"不返回"就等价于"不可安装"，调用方不需要再判一次状态（避免第二处判定）。
     */
    @Override
    @Query("select v from PluginVersion v where v.pluginId in :pluginIds"
            + " and v.status = com.scb.dshhub.domain.plugin.PluginVersionStatus.PUBLISHED"
            + " order by v.publishedAt desc, v.id desc")
    List<PluginVersion> findPublishedByPluginIdIn(@Param("pluginIds") List<Long> pluginIds);

    /** 「我的插件」失败态投影：待上架的上传型来源版本（{@code npm/git} 审核通过即上架，不出现）。 */
    @Override
    @Query("select v from PluginVersion v where v.pluginId in :pluginIds"
            + " and v.submissionSource in ('zip', 'folder')"
            + " and v.status in (com.scb.dshhub.domain.plugin.PluginVersionStatus.PUBLISHING,"
            + " com.scb.dshhub.domain.plugin.PluginVersionStatus.PUBLISH_FAILED)"
            + " order by v.id desc")
    List<PluginVersion> findAwaitingPublicationByPluginIdIn(@Param("pluginIds") List<Long> pluginIds);

    @Override
    @Query(value = """
        SELECT EXISTS (
            SELECT 1 FROM plugin_version
            WHERE plugin_id = :pluginId AND published_at IS NOT NULL
        )
    """, nativeQuery = true)
    boolean existsPublishedByPluginId(@Param("pluginId") Long pluginId);
}
