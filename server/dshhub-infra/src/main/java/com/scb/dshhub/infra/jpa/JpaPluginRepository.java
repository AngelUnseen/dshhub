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
 * <p>包名唯一且不再释放：归档行继续占位，因此查询不需要任何「墓碑」过滤条件。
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
            + "and p.status = com.scb.dshhub.domain.plugin.PluginStatus.ACTIVE "
            + "and p.hidden = false and p.latestVersionId is not null order by p.id")
    List<Plugin> findLockedPublishedByNamespaceIdAndSlug(@Param("namespaceId") Long namespaceId,
                                                      @Param("slug") String slug);

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Plugin p where p.namespaceId = :namespaceId and p.slug = :slug order by p.id desc")
    List<Plugin> findLockedByNamespaceIdAndSlug(@Param("namespaceId") Long namespaceId,
                                              @Param("slug") String slug);

    @Override
    @Query("select p from Plugin p where p.namespaceId = :namespaceId and p.slug = :slug")
    List<Plugin> findByNamespaceIdAndSlug(@Param("namespaceId") Long namespaceId,
                                         @Param("slug") String slug);

    @Override
    @Query("select p from Plugin p where p.packageName = :packageName")
    Optional<Plugin> findActiveByPackageName(@Param("packageName") String packageName);

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Plugin p where p.packageName = :packageName")
    Optional<Plugin> findLockedActiveByPackageName(@Param("packageName") String packageName);

    @Override
    @Query("select p from Plugin p where p.createdBy = :createdBy order by p.updatedAt desc nulls last, p.id desc")
    Page<Plugin> findByCreatedBy(@Param("createdBy") String createdBy, Pageable pageable);

    @Override
    @Query("select p from Plugin p where p.ownerId = :ownerId and p.hidden = false "
            + "and p.status <> com.scb.dshhub.domain.plugin.PluginStatus.ARCHIVED "
            + "order by p.updatedAt desc nulls last, p.id desc")
    Page<Plugin> findByOwnerId(@Param("ownerId") String ownerId, Pageable pageable);
}
