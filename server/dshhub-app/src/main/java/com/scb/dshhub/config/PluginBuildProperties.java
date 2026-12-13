package com.scb.dshhub.config;

import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.util.Objects;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 服务端构建的开关与预算。
 *
 * <p>{@code enabled} 默认 <b>false</b>：关掉时 {@code BUILD} 降级为「请上传构建产物」，
 * 整条链路与改造前逐字节一致，这是可回退的前提。打开开关前必须先起 builder 服务，
 * 否则每次源码发布都会走到「构建服务不可用」。
 *
 * <p>用可变的 {@code @ConfigurationProperties} 而不是 {@code record}：这里的每个键都必须有
 * 默认值（缺配置也能启动），而构造器绑定的 record 缺一个键就会启动失败。
 */
@Component
@ConfigurationProperties(prefix = "dshhub.plugin.build")
public class PluginBuildProperties {

    /** {@code DSHHUB_PLUGIN_BUILD_ENABLED}；false 时不构建，全部按旧行为受理。 */
    private boolean enabled = false;

    /** builder 的 HTTP 地址。 */
    private String url = "http://localhost:8090";

    /** 单次构建的读超时；必须小于 {@link #lease}，且大于 builder 内部的硬超时（默认 240s）。 */
    private Duration timeout = Duration.ofSeconds(260);

    /** 自动重试上限（含首次），耗尽后落 {@code BUILD_FAILED}。 */
    private int maxAttempts = 3;

    /** 首次重试退避；后续按 {@code attempts * retryBackoff} 线性放大。 */
    private Duration retryBackoff = Duration.ofSeconds(30);

    /** 认领租约；要大于一次构建的耗时，否则任务会被另一个副本抢走。 */
    private Duration lease = Duration.ofMinutes(10);

    /** worker 轮询间隔。 */
    private long intervalMs = 5_000L;

    /** 单轮认领数；builder 一次只跑一个构建，默认 1。 */
    private int batchSize = 1;

    /** 从未发布版本的产物保留期，超过后清产物并清空 {@code tarball_key}。 */
    private Duration artifactTtl = Duration.ofDays(30);

    /**
     * 源码受理的条目上限。
     *
     * <p>源码树天然比 {@code npm pack} 产物大（{@code test/}、fixture、lockfile 都在），
     * 沿用发布包上限会误拒「包很小、仓库很大」的工程。产物仍按发布包上限判，
     * 两套上限都经 {@code PluginStagedFileListingResponse.Limits} 下发，前端不硬编码。
     */
    private int sourceMaxEntries = 5_000;

    /** 源码受理的解压总量上限。 */
    private long sourceMaxUncompressedBytes = 500L * 1024L * 1024L;

    /** 源码受理的单文件上限。 */
    private long sourceMaxEntryBytes = 32L * 1024L * 1024L;

    @PostConstruct
    void validate() {
        Objects.requireNonNull(url, "dshhub.plugin.build.url must not be null");
        Objects.requireNonNull(timeout, "dshhub.plugin.build.timeout must not be null");
        Objects.requireNonNull(retryBackoff, "dshhub.plugin.build.retry-backoff must not be null");
        Objects.requireNonNull(lease, "dshhub.plugin.build.lease must not be null");
        Objects.requireNonNull(artifactTtl, "dshhub.plugin.build.artifact-ttl must not be null");
        if (maxAttempts < 1) {
            throw new IllegalStateException("dshhub.plugin.build.max-attempts must be at least 1");
        }
        if (batchSize < 1) {
            throw new IllegalStateException("dshhub.plugin.build.batch-size must be at least 1");
        }
        if (lease.compareTo(timeout) <= 0) {
            // 租约短于构建耗时，会把「正在跑的构建」交给第二个副本，产出两份产物。
            throw new IllegalStateException(
                    "dshhub.plugin.build.lease must be longer than dshhub.plugin.build.timeout");
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public Duration getTimeout() {
        return timeout;
    }

    public void setTimeout(Duration timeout) {
        this.timeout = timeout;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public Duration getRetryBackoff() {
        return retryBackoff;
    }

    public void setRetryBackoff(Duration retryBackoff) {
        this.retryBackoff = retryBackoff;
    }

    public Duration getLease() {
        return lease;
    }

    public void setLease(Duration lease) {
        this.lease = lease;
    }

    public long getIntervalMs() {
        return intervalMs;
    }

    public void setIntervalMs(long intervalMs) {
        this.intervalMs = intervalMs;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public Duration getArtifactTtl() {
        return artifactTtl;
    }

    public void setArtifactTtl(Duration artifactTtl) {
        this.artifactTtl = artifactTtl;
    }

    public int getSourceMaxEntries() {
        return sourceMaxEntries;
    }

    public void setSourceMaxEntries(int sourceMaxEntries) {
        this.sourceMaxEntries = sourceMaxEntries;
    }

    public long getSourceMaxUncompressedBytes() {
        return sourceMaxUncompressedBytes;
    }

    public void setSourceMaxUncompressedBytes(long sourceMaxUncompressedBytes) {
        this.sourceMaxUncompressedBytes = sourceMaxUncompressedBytes;
    }

    public long getSourceMaxEntryBytes() {
        return sourceMaxEntryBytes;
    }

    public void setSourceMaxEntryBytes(long sourceMaxEntryBytes) {
        this.sourceMaxEntryBytes = sourceMaxEntryBytes;
    }

    /**
     * 源码受理用的上限：三项取「发布包上限」与「源码上限」中更大的一方。
     *
     * <p>取最大值而不是直接替换，是为了让收紧发布包上限的部署不会意外放松源码侧，
     * 反过来也一样——两套上限各自可配，谁更严都不会被另一套悄悄放宽。
     */
    public com.scb.dshhub.domain.plugin.validation.ArchiveLimits sourceLimits(
            com.scb.dshhub.domain.plugin.validation.ArchiveLimits product) {
        return new com.scb.dshhub.domain.plugin.validation.ArchiveLimits(
                Math.max(product.maxEntries(), sourceMaxEntries),
                Math.max(product.maxUncompressedBytes(), sourceMaxUncompressedBytes),
                Math.max(product.maxEntryBytes(), sourceMaxEntryBytes),
                product.maxTextBytes(),
                product.maxRatio(),
                Math.max(product.bombEntryThresholdBytes(), sourceMaxEntryBytes));
    }
}
