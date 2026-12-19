package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.PluginPublicationTask;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

@Repository
public interface JpaPluginPublicationTaskRepository
        extends JpaRepository<PluginPublicationTask, Long>, PluginPublicationTaskRepository {

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from PluginPublicationTask t where t.pluginVersionId = :versionId")
    Optional<PluginPublicationTask> findByVersionId(@Param("versionId") Long versionId);

    /** 投影一次性取回某批版本的代发诊断，不按行回查（列表页一页只发一条 SQL）。 */
    @Override
    @Query("select t from PluginPublicationTask t where t.pluginVersionId in :versionIds")
    List<PluginPublicationTask> findByVersionIdIn(@Param("versionIds") List<Long> versionIds);

    /** Caller holds a short transaction while changing selected rows to CLAIMED. */
    @Override
    @Query(value = """
            select * from plugin_publication_task
            where (status = 'READY' and next_attempt_at <= :now)
               or (status = 'CLAIMED' and lease_until <= :now)
            order by next_attempt_at, id
            limit :limit for update skip locked
            """, nativeQuery = true)
    List<PluginPublicationTask> findClaimable(@Param("now") Instant now, @Param("limit") int limit);
}
