package com.iflytek.dshhub.domain.plugin;

import java.util.List;
import java.util.Optional;

/** 插件聚合的持久化契约，具体实现在 infra 模块。 */
public interface PluginRepository {

    Optional<Plugin> findById(Long id);

    Optional<Plugin> findLockedById(Long id);

    List<Plugin> findLockedListedByNamespaceIdAndSlug(Long namespaceId, String slug);
    List<Plugin> findLockedByNamespaceIdAndSlug(Long namespaceId, String slug, boolean allowReleased);

    List<Plugin> findByNamespaceIdAndSlug(Long namespaceId, String slug);

    Optional<Plugin> findActiveByPackageName(String packageName);
    Optional<Plugin> findLockedActiveByPackageName(String packageName);
    boolean existsByPackageNameAndBlockedAtIsNotNull(String packageName);

    List<Plugin> findByIdIn(List<Long> ids);

    Plugin save(Plugin plugin);

    void flush();
}
