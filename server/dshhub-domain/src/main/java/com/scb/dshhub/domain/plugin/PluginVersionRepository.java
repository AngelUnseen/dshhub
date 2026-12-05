package com.scb.dshhub.domain.plugin;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 插件版本的持久化契约。 */
public interface PluginVersionRepository {

    Optional<PluginVersion> findById(Long id);

    Optional<PluginVersion> findByPluginIdAndVersion(Long pluginId, String version);

    List<PluginVersion> findByPluginId(Long pluginId);

        /**
         * 一次取多个插件下 {@code status = 'PUBLISHED'} 的版本，按上架时间倒序。
         *
         * <p>语义与 {@code plugin_version.status} 逐字对应：{@code YANKED} / 待审 / 上架中一律不返回，
         * 因此"不返回"就等价于"不可安装"，调用方不需要二次过滤状态。
         */
    List<PluginVersion> findPublishedByPluginIdIn(List<Long> pluginIds);

    /**
     * 代发队列（design §4.6 / tasks.md T13）：{@code status='APPROVED'} 且
     * {@code next_attempt_at <= now} 且 {@code submission_source ∈ {zip, folder}} 的版本。
     *
     * <p>外加一个补充分支：{@code SCAN_PASSED} 且携带 {@code next_attempt_at} 的行——那只能来自
     * 免审失败退回后的一次手动重试（免审空间的版本不落 {@code APPROVED}），没有这一支它们
     * 将永远无法回到队列。新扫描通过（待审）的 {@code SCAN_PASSED} 行不带该列，不会被扫进来。
     */
    List<PluginVersion> findPublishQueued(Instant now, int limit);

    /**
     * 「我的插件」失败态投影：取多个插件下停在待上架态（{@code APPROVED}，或免审退回的
     * {@code SCAN_PASSED}）的上传型来源版本。{@code npm/git} 版本审核通过即上架，不会出现。
     */
    List<PluginVersion> findAwaitingPublicationByPluginIdIn(List<Long> pluginIds);

    PluginVersion save(PluginVersion version);

    /** 删除版本行；调用方必须先解除提交与扫描报告对它的引用。 */
    void delete(PluginVersion version);

    void flush();
}
