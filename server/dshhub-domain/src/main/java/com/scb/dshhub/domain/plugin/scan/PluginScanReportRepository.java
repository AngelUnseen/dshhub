package com.scb.dshhub.domain.plugin.scan;

import java.util.Optional;

/**
 * 不可变扫描记录的持久化契约。
 *
 * <p>新增 {@link #findLatestSucceededByVersionId} 而不是让调用方"取该版本全部报告再自己挑"：
 * 某个版本可能重扫过多次（一张 {@code FAILED} 后跟一张 {@code SUCCESS}），
 * 挑选规则一旦写在调用方，就会有人把失败尝试也当成"有结论"，
 * 于是用户侧拿到一个没有成功扫描的版本（{@code design §7.1} 明确该场景必须 404）。
 */
public interface PluginScanReportRepository {

    Optional<PluginScanReport> findById(Long id);

    Optional<PluginScanReport> findByVersionIdAndAttempt(Long versionId, int attemptNo);

    /**
     * 该版本最近一次 {@code status=SUCCESS} 的报告。
     *
     * @param versionId 插件版本 id
     * @return 最近一次成功报告；从未成功（或只有失败尝试）时为空
     */
    Optional<PluginScanReport> findLatestSucceededByVersionId(Long versionId);

    /** Latest successful report for each requested version, loaded in one batch. */
    java.util.List<PluginScanReport> findLatestSucceededByVersionIdIn(java.util.List<Long> versionIds);

    PluginScanReport save(PluginScanReport report);

    /** Delete every scan report owned by the version before the version row is removed. */
    void detachVersion(Long pluginVersionId);
}
