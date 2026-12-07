package com.scb.dshhub.domain.plugin.metadata;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code plugin_version.metadata_snapshot} 与 {@link PluginMetadata} 之间的编解码。
 *
 * <p>键序固定、逐键写入，与技能侧 {@code SkillPublishService#buildParsedMetadata} 同一手法：
 * 快照是对外可检索的存储契约，键序不稳定会让同一份元数据产出不同字节，
 * 审计比对与人工核对都不可靠。
 *
 * <p>目前只有写入方向：读取侧尚无消费方（详情走聚合列、审核走版本列），
 * 反序列化等真正需要按语义取值的页面出现时再加，届时必须忽略未知键——
 * 历史版本行只写过 {@code name} / {@code version} / {@code enginesDsh} / {@code submissionSource}。
 */
public final class PluginMetadataJson {

    private PluginMetadataJson() {
    }

    /** 固定键序展开成 JSONB 列的内容；与技能侧 parsed metadata 的键一一对应。 */
    public static Map<String, Object> toSnapshot(PluginMetadata metadata) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("name", metadata.name());
        snapshot.put("description", metadata.description());
        snapshot.put("version", metadata.version());
        snapshot.put("readme", metadata.body());
        snapshot.put("packageJson", metadata.frontmatter());
        snapshot.put("displayNameOverride", metadata.displayNameOverride());
        snapshot.put("summaryOverride", metadata.summaryOverride());
        snapshot.put("overviewOverride", metadata.overviewOverride());
        snapshot.put("presentationInheritedFrom", metadata.presentationInheritedFrom());
        return snapshot;
    }
}
