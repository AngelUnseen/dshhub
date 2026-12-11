package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.plugin.PluginVersion;
import java.util.Objects;

/**
 * 一个可收录的已上架版本。
 *
 * <p>扫描结论不再参与收录（与技能侧一致），"扫的就是发的"改由扫描消费侧校验：
 * 暂存制品在交给扫描器前会与 {@code plugin_version.sha512} 比对，不一致即失败。
 * 因此这里只需要版本聚合本身，不需要第二份指纹。
 *
 * @param version 版本聚合
 */
public record PluginIndexVersionRow(PluginVersion version) {

    public PluginIndexVersionRow {
        Objects.requireNonNull(version, "version must not be null");
    }

    public static PluginIndexVersionRow of(PluginVersion version) {
        return new PluginIndexVersionRow(version);
    }
}
