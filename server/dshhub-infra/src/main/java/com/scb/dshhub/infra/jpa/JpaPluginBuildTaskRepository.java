package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.build.PluginBuildTask;
import com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface JpaPluginBuildTaskRepository
        extends JpaRepository<PluginBuildTask, Long>, PluginBuildTaskRepository {

    @Override
    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from PluginBuildTask t where t.pluginVersionId = :versionId")
    Optional<PluginBuildTask> findByVersionId(@Param("versionId") Long versionId);

    @Override
    @Query("select t from PluginBuildTask t where t.pluginVersionId in :versionIds")
    List<PluginBuildTask> findByVersionIdIn(@Param("versionIds") List<Long> versionIds);

    /** 认领用：调用方持短事务，{@code skip locked} 让多副本各拿各的。 */
    @Override
    @Query(value = """
            select * from plugin_build_task
            where (status = 'PENDING' and next_attempt_at <= :now)
               or (status = 'CLAIMED' and lease_until <= :now)
            order by next_attempt_at, id
            limit :limit for update skip locked
            """, nativeQuery = true)
    List<PluginBuildTask> findClaimable(@Param("now") Instant now, @Param("limit") int limit);
}
