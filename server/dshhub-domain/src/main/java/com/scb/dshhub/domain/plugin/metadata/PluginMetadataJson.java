package com.scb.dshhub.domain.plugin.metadata;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code plugin_version.parsed_metadata_json} 与 {@link PluginMetadata} 之间的编解码。
 *
 * <p>键序与键名与技能侧 {@code SkillPublishService#buildParsedMetadata} 完全一致：
 * {@code name} / {@code description} / {@code version} / {@code body} / {@code frontmatter} /
 * {@code displayNameOverride} / {@code shortDescriptionOverride} / {@code overviewOverride} /
 * {@code presentationInheritedFrom}。快照是对外可检索的存储契约，键序不稳定会让同一份元数据
 * 产出不同字节，审计比对与人工核对都不可靠。
 *
 * <p>读取侧刻意宽松（忽略未知键）：历史版本行只写过 {@code name} / {@code version} /
 * {@code enginesDsh} / {@code submissionSource}，缺键必须反序列化成 {@code null}，
 * 而不是让版本继承或投影因为旧数据打不开。
 */
public final class PluginMetadataJson {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final ObjectReader READER = MAPPER.readerFor(PluginMetadata.class)
            .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private PluginMetadataJson() {
    }

    /** 固定键序展开成 JSONB 列的内容；与技能侧 parsed metadata 的键一一对应。 */
    public static Map<String, Object> toSnapshot(PluginMetadata metadata) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("name", metadata.name());
        snapshot.put("description", metadata.description());
        snapshot.put("version", metadata.version());
        snapshot.put("body", metadata.body());
        snapshot.put("frontmatter", metadata.frontmatter());
        snapshot.put("displayNameOverride", metadata.displayNameOverride());
        snapshot.put("shortDescriptionOverride", metadata.shortDescriptionOverride());
        snapshot.put("overviewOverride", metadata.overviewOverride());
        snapshot.put("presentationInheritedFrom", metadata.presentationInheritedFrom());
        return snapshot;
    }

    /**
     * 序列化成落库原文，供 {@code StagedPackage} 携带、{@code setParsedMetadataJson} 写入。
     *
     * @throws IllegalStateException 序列化失败（元数据里出现不可序列化的值）
     */
    public static String toJson(PluginMetadata metadata) {
        try {
            return MAPPER.writeValueAsString(toSnapshot(metadata));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize plugin metadata snapshot", e);
        }
    }

    /**
     * 反序列化落库原文，供版本继承读取上一版快照。
     *
     * <p>与技能侧 {@code SkillPublishService} 读 {@code publish.getParsedMetadataJson()} 同角色：
     * 缺键即 {@code null} 字段，未知键忽略，历史行不会让新版本发布失败。
     *
     * @param json 版本行里的快照原文
     * @return 元数据；{@code null} / 空白返回 {@code null}
     * @throws IllegalStateException 快照已损坏（不是合法 JSON 或字段类型不符）
     */
    public static PluginMetadata fromJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return READER.readValue(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("corrupted plugin metadata snapshot", e);
        }
    }
}
