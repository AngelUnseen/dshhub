package com.scb.dshhub.domain.plugin;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 异步提交状态机的持久化契约。 */
public interface PluginSubmitRepository {

    Optional<PluginSubmit> findById(Long id);

    Optional<PluginSubmit> findActiveByPackageNameAndVersion(String packageName, String version);

    /**
     * 已收敛为 {@code PUBLISHED} 的同 {@code name@version} 提交。
     *
     * <p>重复投递（worker 重放、同一条消息被两个副本处理）在这里收敛：
     * 命中即说明"这件事已经成功过一次"，调用方应幂等收敛为已上架，而不是再造一条版本行
     * （{@code uq_plugin_version} 会把它挡成 500）。
     */
    Optional<PluginSubmit> findListedByPackageNameAndVersion(String packageName, String version);

    List<PluginSubmit> findDispatchable(Instant now, int limit);

    List<PluginSubmit> findBySubmitter(String submittedBy);

    /**
     * 按版本行回查提交（代发队列用）：worker 领到 {@code APPROVED} 版本后，
     * 必须沿它回到 submission 才能拿到暂存包键与冻结的 {@code name@version}。
     */
    Optional<PluginSubmit> findByPluginVersionId(Long pluginVersionId);

    PluginSubmit save(PluginSubmit submission);

    void flush();
}
