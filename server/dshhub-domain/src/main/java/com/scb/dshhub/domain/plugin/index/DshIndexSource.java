package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver;

/**
 * 索引 {@code versions[].source}：**只由** {@link PluginDistributionSourceResolver} 的结果填充
 * （design §8.1.1、§8.4 第 7 条）。
 *
 * <p>刻意没有第三种 {@code type}：{@code Unavailable} 只能让构建失败，不能写成占位值
 * （DSH 会整份索引拒绝）。
 *
 * @param type {@code npm} 或 {@code git}
 * @param registry npm 来源的 registry 地址；git 来源为 {@code null}
 * @param url git 来源的仓库地址；npm 来源为 {@code null}
 * @param commit git 来源的 40 位小写提交号；npm 来源为 {@code null}
 */
public record DshIndexSource(String type, String registry, String url, String commit) {

    public static final String TYPE_NPM = "npm";
    public static final String TYPE_GIT = "git";

    public static DshIndexSource npm(String registry) {
        return new DshIndexSource(TYPE_NPM, registry, null, null);
    }

    public static DshIndexSource git(String url, String commit) {
        return new DshIndexSource(TYPE_GIT, null, url, commit);
    }

    public boolean isNpm() {
        return TYPE_NPM.equals(type);
    }

    public boolean isGit() {
        return TYPE_GIT.equals(type);
    }
}
