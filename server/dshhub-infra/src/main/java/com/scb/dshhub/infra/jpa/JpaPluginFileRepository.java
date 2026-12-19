package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** {@code plugin_file} 的 JPA 适配器；唯一性由 {@code uq_plugin_file_path} 兜底。 */
@Repository
public interface JpaPluginFileRepository
        extends JpaRepository<PluginFile, Long>, PluginFileRepository {

    /** 按路径排序，浏览与打包都依赖稳定顺序。 */
    @Override
    @Query("select f from PluginFile f where f.versionId = :versionId order by f.filePath asc")
    List<PluginFile> findByVersionId(@Param("versionId") Long versionId);

    @Override
    @Query("select f from PluginFile f where f.versionId = :versionId and f.filePath = :filePath")
    Optional<PluginFile> findByVersionIdAndFilePath(@Param("versionId") Long versionId,
                                                    @Param("filePath") String filePath);

    @Override
    @Query("select f from PluginFile f where f.versionId in :versionIds"
            + " order by f.versionId asc, f.filePath asc")
    List<PluginFile> findByVersionIdIn(@Param("versionIds") List<Long> versionIds);

    @Override
    void deleteByVersionId(Long versionId);

    @Override
    boolean existsByStorageKeyAndVersionIdNotIn(String storageKey, List<Long> versionIds);
}
