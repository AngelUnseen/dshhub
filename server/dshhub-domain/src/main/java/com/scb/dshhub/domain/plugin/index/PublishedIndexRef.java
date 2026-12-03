package com.scb.dshhub.domain.plugin.index;

/** 版本化索引正文发布成功后返回的对象存储引用。 */
public record PublishedIndexRef(String key, String sha256, long size, long gen) {
}
