package com.scb.dshhub.infra.plugin.index;

import java.time.Instant;

/** {@code plugin-index/current.json} 的指针对象；字段顺序由 T01 冻结，不可调整。 */
public record PluginIndexFilePointer(int format,
                                     long gen,
                                     String key,
                                     String sha256,
                                     long size,
                                     Instant builtAt,
                                     String previous) {
}
