package com.scb.dshhub.dto;

/**
 * 插件包内文件条目：字段与技能侧 {@link SkillFileResponse} 对齐，仅额外带一个
 * {@code binary}（插件需要区分二进制文件，避免按文本返回或预览）。
 *
 * @param id          {@code plugin_file} 行主键；历史版本从整包索引回退时没有行，为 {@code null}
 * @param filePath    包内相对路径
 * @param fileSize    文件字节数
 * @param contentType 登记的内容类型；无登记时按二进制判定回填
 * @param sha256      文件内容 SHA-256；历史版本由整包索引时计算
 * @param binary      是否二进制文件
 */
public record PluginFileResponse(Long id,
                                 String filePath,
                                 long fileSize,
                                 String contentType,
                                 String sha256,
                                 boolean binary) {
}
