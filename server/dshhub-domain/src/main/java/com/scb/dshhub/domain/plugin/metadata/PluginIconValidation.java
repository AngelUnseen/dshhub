package com.scb.dshhub.domain.plugin.metadata;

/**
 * 图标声明与字节的校验结果（原 {@code PluginPackageInspection.IconValidation}）。
 *
 * <p>与元数据模型拆开：图标是"文件字节 + 声明路径"的校验产物，不是 {@code package.json}
 * 的元数据字段，混进 {@link PluginMetadata} 会让同一份记录同时表达两种生命周期。
 *
 * @param valid 是否可用
 * @param extension 判定出的扩展名（{@code svg} / {@code png} / {@code jpg} / {@code webp}），失败为 {@code null}
 * @param contentType 对应的 MIME 类型，失败为 {@code null}
 * @param reasonCode 失败时的稳定原因码，成功为 {@code null}
 * @param reason 失败时的可读原因，成功为 {@code null}
 */
public record PluginIconValidation(boolean valid, String extension, String contentType,
                                   String reasonCode, String reason) {

    public static PluginIconValidation ok(String extension, String contentType) {
        return new PluginIconValidation(true, extension, contentType, null, null);
    }

    public static PluginIconValidation invalid(String reasonCode, String reason) {
        return new PluginIconValidation(false, null, null, reasonCode, reason);
    }

    /** 未声明图标：合法且无图标（索引省略 icon 键，不写占位）。 */
    public static PluginIconValidation absent() {
        return new PluginIconValidation(true, null, null, null, null);
    }
}
