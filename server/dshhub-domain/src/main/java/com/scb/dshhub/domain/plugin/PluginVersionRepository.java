package com.scb.dshhub.domain.plugin;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 插件版本的持久化契约。 */
public interface PluginVersionRepository {

    Optional<PluginVersion> findById(Long id);

    /** Serialize scan attempt changes and scanner callbacks for one version. */
    Optional<PluginVersion> findByIdForUpdate(Long id);

    /** Due scans selected under FOR UPDATE SKIP LOCKED for competing workers. */
    List<PluginVersion> findDispatchableScans(Instant now, int limit);

    Optional<PluginVersion> findByPluginIdAndVersion(Long pluginId, String version);

    List<PluginVersion> findByPluginId(Long pluginId);

    /**
     * 一次取多个插件下的全部版本，供「我的插件」整页生命周期投影使用。
     *
     * <p>批量读是硬要求：逐条 {@link #findByPluginId(Long)} 会让一页 10 行退化成 10 次查询，
     * 而投影本身只在这份内存快照上做比较。
     */
    List<PluginVersion> findByPluginIdIn(List<Long> pluginIds);

    /** 一次取某个插件下指定状态的版本，按上架时间倒序（非管理者只见 {@code PUBLISHED}）。 */
    List<PluginVersion> findByPluginIdAndStatus(Long pluginId, PluginVersionStatus status);

        /**
         * 一次取多个插件下 {@code status = 'PUBLISHED'} 的版本，按上架时间倒序。
         *
         * <p>语义与 {@code plugin_version.status} 逐字对应：{@code YANKED} / 待审 / 上架中一律不返回，
         * 因此"不返回"就等价于"不可安装"，调用方不需要二次过滤状态。
         */
    List<PluginVersion> findPublishedByPluginIdIn(List<Long> pluginIds);

    /** Upload versions with publication in progress or stopped after failure. */
    List<PluginVersion> findAwaitingPublicationByPluginIdIn(List<Long> pluginIds);

    /**
     * 该插件是否已有过已上架版本（已下架版本按 {@code published_at} 落值仍计入）。
     *
     * <p>提交审核时用于确定申请事项：无基线记首次上架，有基线记版本更新。
     */
    boolean existsPublishedByPluginId(Long pluginId);

    PluginVersion save(PluginVersion version);

    /** 删除版本行；调用方必须先解除提交与扫描报告对它的引用。 */
    void delete(PluginVersion version);

    void flush();
}
