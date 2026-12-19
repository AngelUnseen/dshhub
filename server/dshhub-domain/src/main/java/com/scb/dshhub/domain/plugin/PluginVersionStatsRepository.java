package com.scb.dshhub.domain.plugin;

/**
 * 版本级计数的持久化契约，与 {@code SkillVersionStatsRepository} 同形。
 *
 * <p>只声明写入：计数由数据库原地累加（{@code ON CONFLICT ... DO UPDATE}），调用方不需要先读。
 * 刻意不提供 {@code findByPluginVersionId}——目前没有任何界面或接口读版本维度，
 * 缺省一个没人调用的读方法比留一个"看起来能用"的空契约更好。
 */
public interface PluginVersionStatsRepository {

    /**
     * 给指定版本的复制提示词计数 +1；行不存在时插入。
     *
     * @param pluginVersionId 版本 id（唯一键）
     * @param pluginId 冗余的插件 id，仅新建行时使用
     */
    void incrementPromptCopyCount(Long pluginVersionId, Long pluginId);
}
