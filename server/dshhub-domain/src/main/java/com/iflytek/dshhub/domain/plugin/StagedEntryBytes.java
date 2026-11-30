package com.iflytek.dshhub.domain.plugin;

/** 单个暂存文件的字节内容及其识别出的内容类型。 */
public record StagedEntryBytes(String path, byte[] bytes, String contentType, boolean truncated) {
}
