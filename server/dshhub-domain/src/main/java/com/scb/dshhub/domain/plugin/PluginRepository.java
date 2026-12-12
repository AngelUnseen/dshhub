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
    Optional<Plugin> findByNamespaceIdAndSlug(Long namespaceId, String slug);
    Optional<Plugin> findByNamespaceSlugAndSlug(String namespaceSlug, String slug);

    List<Plugin> findByIdIn(List<Long> ids);

    Page<Plugin> findByCreatedBy(String createdBy, Pageable pageable);

    /**
     * 「我的插件」ALL 视图的 owner 快查询：与技能侧
     * {@code SkillRepository#findVisibleByOwnerId} 同名同义——只排除隐藏，归档仍留在全部里。
     */
    Page<Plugin> findVisibleByOwnerId(String ownerId, Pageable pageable);

    Plugin save(Plugin plugin);
    void flush();
    void delete(Plugin plugin);

    /**
     * 复制提示词总数 +1（原子自增，与技能侧 {@code incrementDownloadCount} 同形）。
     *
     * <p>不经过实体读改写：并发点击由数据库单条 UPDATE 串行化，不会互相覆盖。
     *
     * @param pluginId 插件 id
     */
    void incrementPromptCopyCount(Long pluginId);
}
