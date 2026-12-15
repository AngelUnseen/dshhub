package com.scb.dshhub.config;

import java.time.Duration;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 包内文件浏览的开关与资源预算（design §7.6.2 上限表，tasks.md T12）。
 *
 * <p>这里只承载「进程内缓存与请求预算」；三项归档上限（文件数/总解压量/单文件）
 * 属于 {@link PluginPublishProperties}（前缀 {@code dshhub.publish.plugin}），两者同为组件但
 * 配置来源与职责分开。
 *
 * @param browseEnabled       {@code DSHHUB_PLUGIN_FILE_BROWSE_ENABLED}；false 时三个浏览端点一律 503
 * @param indexTimeout        清单请求预算（默认 PT5S）；缓存命中时通常 &lt; 100ms
 * @param readTimeout         单文件请求预算（默认 PT10S）；顺序解压到目标条目，含对象存储读
 * @param indexCacheTtl       清单缓存 TTL（默认 PT10M）；键 = versionId + tarball sha512
 * @param indexCacheMaxEntries 清单缓存最多缓存的版本数（默认 200），超出按加载时间淘汰最旧
 */
@Component
public record PluginStagedFileProperties(boolean browseEnabled,
                                         Duration indexTimeout,
                                         Duration readTimeout,
                                         Duration indexCacheTtl,
                                         int indexCacheMaxEntries) {

    public PluginStagedFileProperties {
        Objects.requireNonNull(indexTimeout, "indexTimeout must not be null");
        Objects.requireNonNull(readTimeout, "readTimeout must not be null");
        Objects.requireNonNull(indexCacheTtl, "indexCacheTtl must not be null");
        if (indexTimeout.isZero() || indexTimeout.isNegative()) {
            throw new IllegalArgumentException("indexTimeout must be positive");
        }
        if (readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("readTimeout must be positive");
        }
        if (indexCacheTtl.isZero() || indexCacheTtl.isNegative()) {
            throw new IllegalArgumentException("indexCacheTtl must be positive");
        }
        if (indexCacheMaxEntries <= 0) {
            throw new IllegalArgumentException("indexCacheMaxEntries must be positive");
        }
    }

    /** Spring 装配入口；{@link #indexCacheMaxEntries()} 的键名保持原配置契约。 */
    @Autowired
    public PluginStagedFileProperties(
            @Value("${dshhub.plugin.file.browse-enabled:true}") boolean browseEnabled,
            @Value("${dshhub.plugin.file.index-timeout:PT5S}") Duration indexTimeout,
            @Value("${dshhub.plugin.file.read-timeout:PT10S}") Duration readTimeout,
            @Value("${dshhub.plugin.file.index-cache-ttl:PT10M}") Duration indexCacheTtl,
            @Value("${dshhub.plugin.file.index-cache-max:200}") Integer indexCacheMaxEntries) {
        this(browseEnabled, indexTimeout, readTimeout, indexCacheTtl, indexCacheMaxEntries.intValue());
    }
}
