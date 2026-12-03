package com.scb.dshhub.domain.plugin.index;

import java.util.Optional;

/** 版本化索引正文对象与不可变指针对象的发布端口。 */
public interface PluginIndexPublisherPort {

    PublishedIndexRef publishVersioned(byte[] body, long gen);

    void switchPointer(PublishedIndexRef ref);

    Optional<IndexPointer> readPointer();

    byte[] readVersioned(String key);

    Optional<String> currentKey();
}
