package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver;

/**
 * 索引 {@code versions[].source}：**只由** {@link PluginDistributionSourceResolver} 的结果填充
 * （design §8.1.1、§8.4 第 7 条）。
 *
 * <p>只有 {@code npm} 一种 {@code type}。四种提交来源（npm / git / zip / folder）在提交后统一
 * 收敛为内部 npm 分发包，索引因此不出现任何 git 地址或提交号——客户端也就无需 SSH 密钥、
 * https 端点或 {@code url.insteadOf} 之类的本地 git 配置（设计裁决：来源收敛）。
 *
 * <p>刻意没有第二种 {@code type}：{@code Unavailable} 只能让构建失败，不能写成占位值
 * （DSH 会整份索引拒绝）。
 *
 * @param type 恒为 {@code npm}
 * @param registry 包所在 registry 的地址
 */
public record DshIndexSource(String type, String registry) {

    public static final String TYPE_NPM = "npm";

    public static DshIndexSource npm(String registry) {
        return new DshIndexSource(TYPE_NPM, registry);
    }

    public boolean isNpm() {
        return TYPE_NPM.equals(type);
    }
}
