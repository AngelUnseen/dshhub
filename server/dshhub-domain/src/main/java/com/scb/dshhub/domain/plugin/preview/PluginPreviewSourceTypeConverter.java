package com.scb.dshhub.domain.plugin.preview;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * 按 {@link PluginPreviewSourceType#dbValue()} 存取枚举。
 *
 * <p>{@code plugin_preview.source_type} 的检查约束只接受小写 {@code zip} / {@code git}，
 * 而 {@code @Enumerated(STRING)} 写入的是枚举常量名（大写）。两者不一致会让每一条预检
 * 记录在插入时撞上 {@code ck_plugin_preview_source_type}（23514），整条预检链路不可用。
 * 这里以数据库为准做显式转换，保证写入值、{@code fromDbValue} 的读取值、约束三者同形。
 */
@Converter(autoApply = true)
public class PluginPreviewSourceTypeConverter
        implements AttributeConverter<PluginPreviewSourceType, String> {

    @Override
    public String convertToDatabaseColumn(PluginPreviewSourceType attribute) {
        return attribute == null ? null : attribute.dbValue();
    }

    @Override
    public PluginPreviewSourceType convertToEntityAttribute(String dbData) {
        return dbData == null ? null : PluginPreviewSourceType.fromDbValue(dbData);
    }
}
