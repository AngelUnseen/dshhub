package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * {@code plugin} 聚合的 JPA 适配器。
 *
 * <p>{@link #findActiveByPackageName} 必须带 {@code name_released_at IS NULL}：释放后的墓碑行
 * 不再占位，否则"释放包名"在读路径上等于没生效。
 */
@Repository
public interface JpaPluginRepository extends JpaRepository<Plugin, Long>, PluginRepository {

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Plugin p where p.id = :id")
    Optional<Plugin> findLockedById(@Param("id") Long id);

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Plugin p where p.namespaceId = :namespaceId and p.slug = :slug "
            + "and p.status = com.scb.dshhub.domain.plugin.PluginStatus.LISTED "
            + "and p.removedAt is null and p.nameReleasedAt is null order by p.id")
    List<Plugin> findLockedListedByNamespaceIdAndSlug(@Param("namespaceId") Long namespaceId,
                                                      @Param("slug") String slug);

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Plugin p where p.namespaceId = :namespaceId and p.slug = :slug "
            + "and (:allowReleased = true or p.nameReleasedAt is null) "
            + "order by case when p.nameReleasedAt is null then 0 else 1 end, p.id desc")
    List<Plugin> findLockedByNamespaceIdAndSlug(@Param("namespaceId") Long namespaceId, @Param("slug") String slug,
                                              @Param("allowReleased") boolean allowReleased);

    @Override
    @Query("select p from Plugin p where p.namespaceId = :namespaceId and p.slug = :slug "
            + "and p.nameReleasedAt is null")
    List<Plugin> findByNamespaceIdAndSlug(@Param("namespaceId") Long namespaceId,
                                         @Param("slug") String slug);

    @Override
    @Query("select p from Plugin p where p.packageName = :packageName and p.nameReleasedAt is null")
    Optional<Plugin> findActiveByPackageName(@Param("packageName") String packageName);

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Plugin p where p.packageName = :packageName and p.nameReleasedAt is null")
    Optional<Plugin> findLockedActiveByPackageName(@Param("packageName") String packageName);

    @Override
    @Query("select p from Plugin p where p.createdBy = :createdBy order by p.updatedAt desc nulls last, p.id desc")
    Page<Plugin> findByCreatedBy(@Param("createdBy") String createdBy, Pageable pageable);

    @Override
    @Query("select p from Plugin p where p.ownerId = :ownerId and p.hidden = false "
            + "and p.status not in (com.scb.dshhub.domain.plugin.PluginStatus.HIDDEN, "
            + "com.scb.dshhub.domain.plugin.PluginStatus.REMOVED) "
            + "order by p.updatedAt desc nulls last, p.id desc")
    Page<Plugin> findByOwnerId(@Param("ownerId") String ownerId, Pageable pageable);
}
