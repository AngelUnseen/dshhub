package com.scb.dshhub.domain.plugin;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/** 插件聚合的持久化契约，具体实现在 infra 模块。 */
public interface PluginRepository {

    Optional<Plugin> findById(Long id);
    Optional<Plugin> findLockedById(Long id);
    Optional<Plugin> findActiveByPackageName(String packageName);
    Optional<Plugin> findLockedActiveByPackageName(String packageName);

    List<Plugin> findByIdIn(List<Long> ids);
    List<Plugin> findByNamespaceIdAndSlug(Long namespaceId, String slug);
    List<Plugin> findByNamespaceSlugAndSlug(String namespaceSlug, String slug);

    Page<Plugin> findByCreatedBy(String createdBy, Pageable pageable);
    Page<Plugin> findByOwnerId(String ownerId, Pageable pageable);

    Plugin save(Plugin plugin);
    void flush();
    void delete(Plugin plugin);
}
