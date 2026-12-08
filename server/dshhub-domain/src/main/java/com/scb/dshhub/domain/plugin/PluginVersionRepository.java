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

    PluginVersion save(PluginVersion version);

    /**
     * 「引用即保留」的唯一判定（决策定稿 §五）：某个暂存键是否已被任何版本引用。
     *
     * <p>刻意做成 {@code exists} 而不是「查出来给我」：调用方只需要一个是/否，
     * 返回实体就等于多一条把 tarballKey 带出持久层的路径。
     */
    boolean existsByStagedTarballKey(String stagedTarballKey);

    /**
     * 按暂存键反查版本行（publish 幂等矩阵的唯一入口）。
     *
     * <p>同一个 fileId 只可能对应一个版本：预检把 {@code name@version} 冻结在行里，
     * publish 无法用同一个 fileId 造出第二个坐标。这条反查就是幂等判定的全部依据。
     */
    Optional<PluginVersion> findByStagedTarballKey(String stagedTarballKey);

    /** 删除版本行；调用方必须先解除提交与扫描报告对它的引用。 */
    void delete(PluginVersion version);

    void flush();
}
