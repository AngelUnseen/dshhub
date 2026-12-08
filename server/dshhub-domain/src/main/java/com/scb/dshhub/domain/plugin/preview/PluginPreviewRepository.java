package com.scb.dshhub.domain.plugin.preview;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 预检行的持久化契约。
 *
 * <p>刻意不提供 {@code findByActorAndNamespace} 这类列表查询：预检行没有「管理页」，
 * 它只有两条访问路径——按 fileId 定位（publish / 撤销），和按 expires_at 清理。
 * 多加一个列表口就等于多一个把 tarballKey 批量吐出去的地方。
 */
public interface PluginPreviewRepository {

    PluginPreview save(PluginPreview preview);

    /** 按裸对象 key 定位；publish 的「归属」与「唯一性」两条校验都从这里出。 */
    Optional<PluginPreview> findByTarballKey(String tarballKey);

    /**
     * 同 {@link #findByTarballKey} 但加行锁。
     *
     * <p>publish 与清理任务会同时命中一行：锁定后 publish 读到的行不可能在本事务内
     * 被清理任务删掉，清理任务也不会删掉一个正在被引用的包。
     */
    Optional<PluginPreview> findByTarballKeyForUpdate(String tarballKey);

    /**
     * 取一批已过期且未被锁住的行，{@code SKIP LOCKED} 避免多实例重复清理。
     *
     * <p>这里只按 {@code expires_at} 过滤；「是否被版本引用」由调用方查
     * {@code plugin_version.staged_tarball_key}，不放进本查询——引用关系的判定口径
     * 必须只有一个，塞进 SQL 就等于出现第二份判定。
     */
    List<PluginPreview> findExpiredForUpdate(Instant now, int limit);

    void delete(PluginPreview preview);

    void flush();
}
