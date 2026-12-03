package com.scb.dshhub.domain.plugin.submit;

/**
 * 提交能力判定所需的两处**全局**配置快照（design §11.1，tasks.md T04）。
 *
 * <p>空间侧的状态与类型不在这里：那条信息属于数据库里的 {@code namespace} 实体，随查询带出。
 * 本记录只承载运维可翻的两个开关，作为一个 bean 注入 app 层，避免把 {@code @Value}
 * 散布到 service / 查询服务 / 控制器三处。
 *
 * <p><b>默认值语义</b>与 {@code application.yml} 既有默认一致：全局 {@code true}、团队 {@code false}。
 * 缺配置时按这两个默认值走，<b>不得</b>在代码里再兜一层与之冲突的默认。
 */
public record PluginSubmitCapabilityConfig(boolean globalPublishEnabled,
                                           boolean teamSpaceSubmitEnabled) {

    /** fail-closed 快照：两个开关都关。仅在无法读到配置时用于测试与防御。 */
    public static PluginSubmitCapabilityConfig failClosed() {
        return new PluginSubmitCapabilityConfig(false, false);
    }
}
