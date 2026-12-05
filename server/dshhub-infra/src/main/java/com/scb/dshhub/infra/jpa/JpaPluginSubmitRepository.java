package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * {@code plugin_submission} 的 JPA 适配器。
 *
 * <p>派发查询必须用 {@code FOR UPDATE SKIP LOCKED}：多副本同时轮询时，锁住的行走另一条连接可见
 * （因此跳过），不会出现"两个 worker 抢同一条提交"。租约（{@code lease_until}）是第二道保险，
 * 处理进程崩掉后由过期租约回收。
 */
@Repository
public interface JpaPluginSubmitRepository
        extends JpaRepository<PluginSubmit, Long>, PluginSubmitRepository {

    @Override
    @Query("""
            select s from PluginSubmit s
            where s.packageName = :packageName and s.version = :version
              and s.status in ('RECEIVED', 'MATERIALIZING', 'SCANNING', 'PENDING_REVIEW', 'PUBLISHING')
            """)
    Optional<PluginSubmit> findActiveByPackageNameAndVersion(
            @Param("packageName") String packageName, @Param("version") String version);

    @Override
    @Query(value = """
            select * from plugin_submission
            where package_name = :packageName and version = :version and status = 'PUBLISHED'
            order by id desc
            limit 1
            """, nativeQuery = true)
    Optional<PluginSubmit> findListedByPackageNameAndVersion(
            @Param("packageName") String packageName, @Param("version") String version);

    @Override
    @Query(value = """
            select * from plugin_submission
            where status = 'RECEIVED'
              and next_attempt_at <= :now
              and (lease_until is null or lease_until <= :now)
            order by next_attempt_at asc, id asc
            limit :limit
            for update skip locked
            """, nativeQuery = true)
    List<PluginSubmit> findDispatchable(@Param("now") Instant now, @Param("limit") int limit);

    @Override
    @Query("select s from PluginSubmit s where s.submittedBy = :submittedBy order by s.id desc")
    List<PluginSubmit> findBySubmitter(@Param("submittedBy") String submittedBy);

    /** 代发队列按版本回查提交：一个版本至多对应一条提交，取最新一条防历史脏数据。 */
    @Override
    @Query(value = """
            select * from plugin_submission
            where plugin_version_id = :versionId
            order by id desc
            limit 1
            """, nativeQuery = true)
    Optional<PluginSubmit> findByPluginVersionId(@Param("versionId") Long versionId);

    @Override
    @Query("select s from PluginSubmit s where s.pluginId = :pluginId order by s.id desc")
    List<PluginSubmit> findByPluginId(@Param("pluginId") Long pluginId);

    @Override
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update PluginSubmit s set s.pluginVersionId = null where s.pluginVersionId = :versionId")
    void detachVersion(@Param("versionId") Long versionId);

    @Override
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from PluginSubmit s where s.pluginId = :pluginId")
    void deleteByPluginId(@Param("pluginId") Long pluginId);
}
