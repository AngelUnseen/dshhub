package com.scb.dshhub.domain.plugin;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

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

    Page<Plugin> findByCreatedBy(String createdBy, Pageable pageable);

    /**
     * 「我的插件」快路径：按独立归属人查询，并排除隐藏 / 状态隐藏 / 已移除的行。
     * createdBy 只保留创建人语义，不再用于工作台归属过滤。
     */
    Page<Plugin> findByOwnerId(String ownerId, Pageable pageable);

    Plugin save(Plugin plugin);

    void flush();
}
