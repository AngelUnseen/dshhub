package com.scb.dshhub.domain.plugin.source;

import com.scb.dshhub.domain.plugin.PluginVersion;
import java.util.Objects;

/**
 * 解析版本的可安装来源；探测失败只能返回"不可用"，绝不静默降级到 git（design §8.1.1）。
 *
 * <p><b>唯一判定点</b>：索引生成与详情页「分发来源」都必须调本接口，任何第二处判定
 * （第二个 {@code instanceof NpmRegistryHttpClient}、第二次 registry 探测、从 {@code submission_source}
 * 回填）都算缺陷（§16 S18）。
 *
 * <p>判据以<b>本地库</b>为准（版本已 {@code PUBLISHED} 才算可分发），不向 registry 询问存在性：
 * 私服会代理公共源，"上游有"不等于"平台发过"。详见
 * {@code DefaultPluginDistributionSourceResolver} 的类注释。
 *
 * <p>入参为什么仍然需要包名：判定结果要落成安装坐标（{@code name@version} + registry），
 * 只给 {@link PluginVersion} 拼不出来。因此唯一入口取
 * {@link #resolve(String, PluginVersion, ProbeContext)}；2 参重载保留给"手上只有版本行"的
 * 调用方，它拿不到包名时会返回 {@code Unavailable("PACKAGE_NAME_MISSING")} 而<b>不是</b>猜一个来源。
 */
public interface PluginDistributionSourceResolver {

    /**
     * 唯一判定入口。
     *
     * @param packageName npm 包名；{@code null} 表示调用方无法提供（结果必为
     *     {@code Unavailable("PACKAGE_NAME_MISSING")}）
     * @param version 版本行
     * @param ctx 本次构建的探测上下文（记忆化 / 预算 / 并发上限）
     * @return {@code Npm} / {@code Git} / {@code Unavailable}，永不返回 {@code null}
     */
    DistributionSource resolve(String packageName, PluginVersion version, ProbeContext ctx);

    /** 2 参重载：没有包名就拼不出安装坐标，交由实现返回 {@code Unavailable}。 */
    default DistributionSource resolve(PluginVersion version, ProbeContext ctx) {
        Objects.requireNonNull(version, "version must not be null");
        return resolve(null, version, ctx);
    }
}
