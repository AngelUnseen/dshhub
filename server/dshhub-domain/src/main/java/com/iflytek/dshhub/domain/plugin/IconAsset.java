package com.iflytek.dshhub.domain.plugin;

/** 图标字节及对象键；对象键用于生成索引内的相对路径引用。 */
public record IconAsset(String key, byte[] bytes, String contentType) {
}
