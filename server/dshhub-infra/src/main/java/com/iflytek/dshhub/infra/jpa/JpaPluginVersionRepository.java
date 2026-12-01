package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.plugin.PluginVersion;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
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
}
