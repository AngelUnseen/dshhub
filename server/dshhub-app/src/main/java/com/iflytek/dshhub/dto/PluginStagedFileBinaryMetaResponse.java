package com.iflytek.dshhub.dto;

/**
 * 二进制条目的内容端点响应：200 + 元信息、不返回任何字节（design §7.2），
 * 由前端提示改走下载端点。
 *
 * @param binary       恒为 {@code true}（前端据此切换到"二进制"展示分支）
 * @param detectedType 判定出的内容类型（如 {@code application/octet-stream}）
 * @param path         包内相对路径
 * @param size         文件字节数
 * @param sensitive    是否命中敏感文件标记（只标记、不隐藏、不阻断，§7.6.3）
 */
public record PluginStagedFileBinaryMetaResponse(boolean binary,
                                                 String detectedType,
                                                 String path,
                                                 long size,
                                                 boolean sensitive) {
}
