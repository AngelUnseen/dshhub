package com.scb.dshhub.domain.plugin.metadata;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把 {@code package.json} 的键值映射成 {@link PluginMetadata}。
 *
 * <p>与技能侧 {@code SkillMetadataParser} 的分工差异是刻意的：技能侧"拆 frontmatter → 校验 →
 * 建模"在一个类里完成，插件侧的结构校验留在 {@code PluginPackageInspector}——那里产出的错误码
 * 属于已冻结的对外契约（{@code PluginMarketContract.SYNCHRONOUS_ERROR_CODES}），且被同步受理
 * 与异步物化两条路径共用。本类因此只做纯映射，不判断合法性、不抛业务异常。
 *
 * <p>输入是已经解析好的映射而不是字节：调用方（{@code PluginPackageInspector}）必须先完成
 * JSON 解析与结构校验，避免同一次提交把同一份 {@code package.json} 解析两遍。
 */
public class PluginMetadataParser {

    /**
     * @param packageJson {@code package.json} 的根对象映射；{@code null} 视为空对象
     * @return 只含解析字段的元数据，覆盖值与 README 均由后续步骤补齐
     */
    public PluginMetadata parse(Map<String, Object> packageJson) {
        Map<String, Object> values = immutableCopy(packageJson);
        return new PluginMetadata(
                text(values, "name"),
                text(values, "description"),
                text(values, "version"),
                null,
                values);
    }

    /**
     * 保留插入顺序的不可变副本：{@code Map.copyOf} 会拒绝 {@code null} 值，
     * 而 {@code package.json} 里出现 {@code "repository": null} 完全合法。
     */
    private Map<String, Object> immutableCopy(Map<String, Object> packageJson) {
        if (packageJson == null || packageJson.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(packageJson));
    }

    private static String text(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (!(value instanceof String text) || text.strip().isEmpty()) {
            return null;
        }
        return text.strip();
    }
}
