package com.scb.dshhub.domain.plugin.source;

/**
 * 已上架版本的分发来源；刻意封闭为两种，探测失败只能返回 Unavailable，不得静默降级。
 *
 * <p>没有 {@code Git} 这一支：四种提交来源在提交后统一收敛为内部 npm 分发包，索引与安装命令
 * 都只认 npm。镜像里查不到该 {@code name@version} 说明代发尚未完成——那是"不可分发"，
 * 只能是 {@link Unavailable}（构建/展示一律 fail closed），绝不允许客户端去 clone 仓库。
 */
public sealed interface DistributionSource permits DistributionSource.Npm,
        DistributionSource.Unavailable {

    String kind();

    record Npm(String registryUrl, String packageName, String version) implements DistributionSource {
        @Override
        public String kind() {
            return "npm";
        }
    }

    record Unavailable(String reasonCode) implements DistributionSource {
        @Override
        public String kind() {
            return "unavailable";
        }
    }
}
