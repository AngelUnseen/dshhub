package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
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
    @Query("select p from Plugin p join Namespace n on p.namespaceId = n.id "
            + "where n.slug = :namespaceSlug and p.slug = :slug")
    Optional<Plugin> findByNamespaceSlugAndSlug(@Param("namespaceSlug") String namespaceSlug,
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

    /**
     * 「我的插件」ALL 视图：与「我的技能」同口径——只排除隐藏，归档仍留在全部里，
     * 归档独占的是 ARCHIVED 筛选，不是 ALL。
     */
    @Override
    @Query("select p from Plugin p where p.ownerId = :ownerId and p.hidden = false "
            + "order by p.updatedAt desc nulls last, p.id desc")
    Page<Plugin> findVisibleByOwnerId(@Param("ownerId") String ownerId, Pageable pageable);

    /**
     * 复制提示词总数 +1，与 {@code SkillJpaRepository#incrementDownloadCount} 同形：
     * 原子自增，不做"读-改-写"，也不刷新内存实体。
     */
    @Override
    @Modifying
    @Transactional
    @Query("UPDATE Plugin p SET p.promptCopyCount = p.promptCopyCount + 1 WHERE p.id = :pluginId")
    void incrementPromptCopyCount(@Param("pluginId") Long pluginId);
}
