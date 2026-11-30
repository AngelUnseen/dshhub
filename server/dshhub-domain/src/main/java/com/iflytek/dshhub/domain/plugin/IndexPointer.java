package com.iflytek.dshhub.domain.plugin;

import java.time.Instant;

/** {@code dsh/index/current.json} 的指针对象；字段顺序由 T01 冻结，不可调整。 */
public record IndexPointer(int format,
                           long gen,
                           String key,
                           String sha256,
                           long size,
                           Instant builtAt,
                           IndexPointer previous) {
}
