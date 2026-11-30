package com.iflytek.dshhub.domain.plugin;

/** 解析版本的可安装来源；探测失败只能返回不可用，绝不静默降级到 git（§8.1.1）。 */
public interface PluginDistributionSourceResolver {

    DistributionSource resolve(PluginVersion version, ProbeContext ctx);
}
