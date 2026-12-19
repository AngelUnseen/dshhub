package com.scb.dshhub.domain.plugin;

import java.util.List;
import java.util.Optional;

/**
 * 版本成员文件的仓储契约；与 {@code SkillFileRepository} 一一对位。
 */
public interface PluginFileRepository {

    List<PluginFile> findByVersionId(Long versionId);

    Optional<PluginFile> findByVersionIdAndFilePath(Long versionId, String filePath);

    List<PluginFile> findByVersionIdIn(List<Long> versionIds);

    PluginFile save(PluginFile file);

    <S extends PluginFile> List<S> saveAll(Iterable<S> files);

    void deleteByVersionId(Long versionId);

    boolean existsByStorageKeyAndVersionIdNotIn(String storageKey, List<Long> versionIds);
}
