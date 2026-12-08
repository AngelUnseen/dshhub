package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.preview.PluginPreview;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewRepository;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** {@code plugin_preview} 的 JPA 适配器；唯一性由 {@code uq_plugin_preview_tarball_key} 兜底。 */
@Repository
public interface PluginPreviewJpaRepository
        extends JpaRepository<PluginPreview, Long>, PluginPreviewRepository {

    @Override
    @Query("select p from PluginPreview p where p.tarballKey = :tarballKey")
    Optional<PluginPreview> findByTarballKey(@Param("tarballKey") String tarballKey);

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PluginPreview p where p.tarballKey = :tarballKey")
    Optional<PluginPreview> findByTarballKeyForUpdate(@Param("tarballKey") String tarballKey);

    /**
     * 与 {@code findDispatchableScans} 同一套取批方式：{@code for update skip locked}。
     *
     * <p>必须走原生 SQL：JPQL 不支持 {@code skip locked}，而少这一句，
     * 多实例部署下每个实例都会取到同一批行，然后互相等待行锁到超时。
     */
    @Override
    @Query(value = """
            select * from plugin_preview
            where expires_at <= :now
            order by expires_at asc
            limit :limit
            for update skip locked
            """, nativeQuery = true)
    List<PluginPreview> findExpiredForUpdate(@Param("now") Instant now, @Param("limit") int limit);
}
