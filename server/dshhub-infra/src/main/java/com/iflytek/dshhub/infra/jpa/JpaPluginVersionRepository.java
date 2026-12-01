package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.plugin.PluginVersion;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVersionStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** {@code plugin_version} 的 JPA 适配器；唯一性由 {@code uq_plugin_version} 兜底。 */
@Repository
public interface JpaPluginVersionRepository
        extends JpaRepository<PluginVersion, Long>, PluginVersionRepository {

    @Override
    @Query("select v from PluginVersion v where v.pluginId = :pluginId and v.version = :version")
    Optional<PluginVersion> findByPluginIdAndVersion(@Param("pluginId") Long pluginId,
                                                     @Param("version") String version);

    @Override
    @Query("select v from PluginVersion v where v.pluginId = :pluginId order by v.id desc")
    List<PluginVersion> findByPluginId(@Param("pluginId") Long pluginId);

    /**
     * 批量取已上架版本，按上架时间倒序（索引 {@code versions[]} 与详情页历史都用它）。
     *
     * <p>过滤条件只有 {@code status = LISTED}：{@code YANKED} 天然被排除，
     * 因此"不返回"就等价于"不可安装"，调用方不需要再判一次状态（避免第二处判定）。
     */
    @Override
    @Query("select v from PluginVersion v where v.pluginId in :pluginIds"
            + " and v.status = com.iflytek.dshhub.domain.plugin.PluginVersionStatus.LISTED"
            + " order by v.publishTimestamp desc, v.id desc")
    List<PluginVersion> findListedByPluginIdIn(@Param("pluginIds") List<Long> pluginIds);
}
