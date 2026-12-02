package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.plugin.PluginSubmission;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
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
public interface JpaPluginSubmissionRepository
        extends JpaRepository<PluginSubmission, Long>, PluginSubmissionRepository {

    @Override
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from PluginSubmission s where s.id = :id")
    Optional<PluginSubmission> findLockedById(@Param("id") Long id);

    @Override
    @Query("""
            select s from PluginSubmission s
            where s.packageName = :packageName and s.version = :version
              and s.status in ('RECEIVED', 'MATERIALIZING', 'SCANNING', 'REVIEW_PENDING', 'PUBLISHING')
            """)
    Optional<PluginSubmission> findActiveByPackageNameAndVersion(
            @Param("packageName") String packageName, @Param("version") String version);

    @Override
    @Query(value = """
            select * from plugin_submission
            where package_name = :packageName and version = :version and status = 'LISTED'
            order by id desc
            limit 1
            """, nativeQuery = true)
    Optional<PluginSubmission> findListedByPackageNameAndVersion(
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
    List<PluginSubmission> findDispatchable(@Param("now") Instant now, @Param("limit") int limit);

    @Override
    @Query("select s from PluginSubmission s where s.submittedBy = :submittedBy order by s.id desc")
    List<PluginSubmission> findBySubmitter(@Param("submittedBy") String submittedBy);

    /** 代发队列按版本回查提交：一个版本至多对应一条提交，取最新一条防历史脏数据。 */
    @Override
    @Query(value = """
            select * from plugin_submission
            where plugin_version_id = :versionId
            order by id desc
            limit 1
            """, nativeQuery = true)
    Optional<PluginSubmission> findByPluginVersionId(@Param("versionId") Long versionId);
}
