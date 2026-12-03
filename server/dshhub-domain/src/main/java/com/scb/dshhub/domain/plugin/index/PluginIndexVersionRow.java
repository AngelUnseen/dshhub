package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.plugin.PluginVersion;
import java.util.Objects;

/**
 * 已上架版本行 + 扫描报告的 tarball 指纹，用于 design §8.4 第 15 条"扫的就是发的"断言。
 *
 * <p>为什么指纹单独传：{@code plugin_version.sha512} 是"发布时记账的指纹"，
 * 最新成功报告的 {@code tarball_sha512} 是"实际扫过的指纹"，两者必须相等。
 * 任一为空时不做断言（npm 直上来源没有本地 tarball），只在双方都有值时比对——
 * 这条断言的存在意义是抓"重新解析 latest 导致扫的和发的不是同一份"，而不是惩罚缺字段。
 *
 * @param version 版本聚合
 * @param reportTarballSha512 最新成功报告的 {@code tarball_sha512}；无报告为 {@code null}
 */
public record PluginIndexVersionRow(PluginVersion version, String reportTarballSha512) {

    public PluginIndexVersionRow {
        Objects.requireNonNull(version, "version must not be null");
    }

    public static PluginIndexVersionRow of(PluginVersion version) {
        return new PluginIndexVersionRow(version, null);
    }
}
