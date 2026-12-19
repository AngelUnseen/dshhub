package com.scb.dshhub.infra.plugin.index;

/** 索引正文发布成功后返回的对象存储引用。 */
public record PluginIndexFileRef(String key, String sha256, long size, long gen) {
}
