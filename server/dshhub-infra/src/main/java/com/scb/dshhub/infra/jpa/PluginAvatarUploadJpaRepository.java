package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.PluginAvatarUpload;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 插件头像私有暂存的持久化适配器；查询口径与 {@code SkillAvatarUploadJpaRepository} 同形。 */
public interface PluginAvatarUploadJpaRepository extends JpaRepository<PluginAvatarUpload, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM PluginAvatarUpload u WHERE u.id = :id")
    Optional<PluginAvatarUpload> findLockedById(@Param("id") String id);

    /** 只清理「未被任何版本引用」的过期暂存图：已绑定的是版本资产，删了就回不去。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM PluginAvatarUpload u WHERE u.pluginVersionId IS NULL AND u.objectKey IS NOT NULL "
            + "AND u.expiresAt <= :now ORDER BY u.expiresAt")
    List<PluginAvatarUpload> findExpired(@Param("now") Instant now, Pageable page);
}
