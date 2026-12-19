package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.PluginVersionStats;
import com.scb.dshhub.domain.plugin.PluginVersionStatsRepository;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 版本级计数的 JPA 适配器，与 {@link SkillVersionStatsJpaRepository} 逐项对应。
 *
 * <p>自增用一条 native UPSERT 完成：计数不需要"先查后写"，也不需要悲观锁——
 * 唯一键冲突由 PostgreSQL 的 {@code ON CONFLICT} 吸收，并发点击不会丢计数。
 */
@Repository
public interface PluginVersionStatsJpaRepository
        extends JpaRepository<PluginVersionStats, Long>, PluginVersionStatsRepository {

    @Override
    @Modifying
    @Transactional
    @Query(
            value = """
                    INSERT INTO plugin_version_stats (plugin_version_id, plugin_id, prompt_copy_count, updated_at)
                    VALUES (:pluginVersionId, :pluginId, 1, CURRENT_TIMESTAMP)
                    ON CONFLICT (plugin_version_id)
                    DO UPDATE SET prompt_copy_count = plugin_version_stats.prompt_copy_count + 1,
                                  updated_at = CURRENT_TIMESTAMP
                    """,
            nativeQuery = true
    )
    void incrementPromptCopyCount(@Param("pluginVersionId") Long pluginVersionId,
                                  @Param("pluginId") Long pluginId);
}
