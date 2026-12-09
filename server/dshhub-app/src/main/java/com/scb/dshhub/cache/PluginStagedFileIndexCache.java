package com.scb.dshhub.cache;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;


import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.scb.dshhub.config.PluginStagedFileProperties;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

/**
 * 暂存包清单的进程内只读缓存（design §7.6.2）。
 *
 * <p>契约逐条对应 §7.6：
 * <ul>
 *   <li><b>键 = {@code (versionId, tarball sha512)}</b>：sha 变了必然重解压，
 *       同 sha 的字节内容寻址不变，TTL 内命中不再遍历；</li>
 *   <li><b>single-flight</b>：并发未命中只解压一次，其余等待同一份结果
 *       （§7.6.1 的"同一版本被两个审核人同时浏览"变体）；</li>
 *   <li><b>失败不缓存</b>：解压超限/篡改/不安全等失败结果不进缓存，下次请求重新走全量校验；</li>
 *   <li><b>TTL + 容量上限</b>：TTL 由 {@code DSHHUB_PLUGIN_FILE_INDEX_CACHE_TTL} 控制，
 *       容量由 {@code DSHHUB_PLUGIN_FILE_INDEX_CACHE_MAX} 控制，超出淘汰最旧。</li>
 * </ul>
 *
 * <p>线程模型：{@link #get} 是同步方法（synchronized），未命中时把 loader 提交到
 * 虚拟线程执行器后在本线程等待——不同提交之间的装载会短暂串行，这是刻意换来的简单性：
 * 未命中的代价是"一次 tgz 顺序遍历"，串行不会把命中路径拖慢（命中路径只做一次 map 读）。
 */
@Component
public final class PluginStagedFileIndexCache {

    private record CachedListing(StagedFileListing listing, Instant loadedAt) {
    }

    private final PluginStagedFileProperties properties;
    private final Clock clock;
    private final Map<String, CachedListing> listings = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<StagedFileListing>> flights = new ConcurrentHashMap<>();
    private final ExecutorService loaderExecutor;

    public PluginStagedFileIndexCache(PluginStagedFileProperties properties, Clock clock) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.loaderExecutor = Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * 取清单；未命中或 TTL 过期时执行 {@code loader}（并发同键只执行一次）。
     *
     * @param versionId 版本 id（缓存键的一部分）
     * @param sha512       该版本记录在案的 tarball sha512（缓存键的另一部分）
     * @param loader       未命中时的装载闭包，只会遍历一次暂存 tarball
     * @return 可用的清单快照
     * @throws LocalizedDomainException 装载失败（超限 400 / 不安全 400）或超出清单请求预算时抛出
     */
    public synchronized StagedFileListing get(Long versionId, String sha512,
                                              Supplier<StagedFileListing> loader) {
        Objects.requireNonNull(versionId, "versionId must not be null");
        Objects.requireNonNull(sha512, "sha512 must not be null");
        Objects.requireNonNull(loader, "loader must not be null");
        String key = versionId + ":" + sha512;
        Instant now = Instant.now(clock);

        CachedListing cached = listings.get(key);
        if (cached != null && !isExpired(cached, now)) {
            return cached.listing();
        }

        CompletableFuture<StagedFileListing> flight = flights.get(key);
        if (flight == null) {
            flight = CompletableFuture.supplyAsync(loader::get, loaderExecutor);
            flights.put(key, flight);
        }
        StagedFileListing listing = await(key, flight);
        listings.put(key, new CachedListing(listing, now));
        flights.remove(key, flight);
        evictIfOverCapacity();
        return listing;
    }

    /** 当前缓存的键数量（运维观测用）。 */
    public synchronized int size() {
        return listings.size();
    }

    /** 清空缓存（运维处置时使用）。 */
    public synchronized void invalidate() {
        listings.clear();
        flights.values().forEach(flight -> flight.cancel(true));
        flights.clear();
    }

    /** 释放装载执行器（应用关闭时由容器管理生命周期；测试结束可主动调用）。 */
    @PreDestroy
    public void shutdown() {
        loaderExecutor.shutdownNow();
    }

    private boolean isExpired(CachedListing cached, Instant now) {
        Instant expiresAt = cached.loadedAt().plus(properties.indexCacheTtl());
        return expiresAt.isBefore(now);
    }

    private StagedFileListing await(String key, CompletableFuture<StagedFileListing> flight) {
        try {
            return flight.get(properties.indexTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException failure) {
            flight.cancel(true);
            flights.remove(key, flight);
            // 清单请求预算超限与"超限拒绝整次浏览"同一语义（§7.6.2：预算超限整次拒绝，不截断）。
            throw limitExceeded("indexTimeout", properties.indexTimeout().toMillis());
        } catch (ExecutionException failure) {
            flights.remove(key, flight);
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            if (cause instanceof LocalizedDomainException pluginFailure) {
                throw pluginFailure;
            }
            if (cause instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            throw new IllegalStateException("staged file index loading failed", cause);
        } catch (InterruptedException failure) {
            flights.remove(key, flight);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("staged file index loading interrupted", failure);
        }
    }

    private void evictIfOverCapacity() {
        while (listings.size() > properties.indexCacheMaxEntries()) {
            String oldestKey = null;
            Instant oldest = null;
            for (Map.Entry<String, CachedListing> candidate : listings.entrySet()) {
                if (oldest == null || candidate.getValue().loadedAt().isBefore(oldest)) {
                    oldest = candidate.getValue().loadedAt();
                    oldestKey = candidate.getKey();
                }
            }
            if (oldestKey == null) {
                return;
            }
            listings.remove(oldestKey);
        }
    }

    private static LocalizedDomainException limitExceeded(String limit, long limitValue) {
        return new DomainBadRequestException("plugin.error.stagedArchiveLimitExceeded", "PLUGIN_ARCHIVE_LIMIT_EXCEEDED", Map.of("limit", limit, "limitValue", limitValue));
    }
}
