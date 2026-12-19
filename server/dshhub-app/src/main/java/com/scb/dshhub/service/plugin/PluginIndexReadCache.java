package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.PluginMarketContract;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * {@code /dsh/index.json} 的进程内只读缓存（design §4.4 时序图）。
 *
 * <p>缓存只解决一件事：DSH 每 60s 拉一次，读路径不必每次都去对象存储搬几 MB。
 * 正确性由 <b>指针 gen 比对</b>保证，而不是靠 TTL：
 * <ol>
 *   <li>指针 {@code gen} 与缓存不一致 → 必须重读正文（新一代已发布）；</li>
 *   <li>指针 {@code gen} 一致但 TTL 过期 → <b>只刷新 TTL</b>，不重读正文
 *       （design §4.4 的 {@code refreshTtl}：内容寻址语义下同 gen 的字节不会变）；</li>
 *   <li>指针缺失（首次部署前）→ 上游返回 404，缓存不参与。</li>
 * </ol>
 *
 * <p>线程安全：读路径多线程并发，写只有 worker 一处在切指针后读；用 {@code synchronized}
 * 把"判定 + 替换"做成一个原子段，避免两个线程各读一次正文。缓存本身不做失效通知
 * （多副本没有可靠的进程内广播），只靠 gen 比对收敛。
 */
@Component
public final class PluginIndexReadCache {

    /**
     * 一次读取的结果。
     *
     * @param bytes 索引字节（UTF-8 JSON）
     * @param etag 强 ETag {@code "dsh-gen-{gen}"}
     * @param gen 世代号
     * @param loadedAt 正文加载时刻（TTL 起点）
     */
    public record Snapshot(byte[] bytes, String etag, long gen, Instant loadedAt) {

        public Snapshot {
            Objects.requireNonNull(bytes, "bytes must not be null");
            Objects.requireNonNull(etag, "etag must not be null");
        }

        boolean isFresh(Instant now, long ttlSeconds) {
            return !loadedAt.plus(Duration.ofSeconds(ttlSeconds)).isBefore(now);
        }
    }

    private final Clock clock;
    private final long ttlSeconds;
    private volatile Snapshot snapshot;

    /** Spring 装配入口：TTL 的非正值与空值按原工厂语义回退到 60 秒。 */
    @Autowired
    public PluginIndexReadCache(Clock clock,
                                @Value("${dshhub.plugin.index.cache-ttl:PT60S}") Duration cacheTtl) {
        this(clock, cacheTtl == null || cacheTtl.isZero() || cacheTtl.isNegative()
                ? 60L : cacheTtl.toSeconds());
    }

    public PluginIndexReadCache(Clock clock, long ttlSeconds) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        if (ttlSeconds <= 0) {
            throw new IllegalArgumentException("ttlSeconds must be positive");
        }
        this.ttlSeconds = ttlSeconds;
    }

    public long ttlSeconds() {
        return ttlSeconds;
    }

    /**
     * 取当前索引。
     *
     * @param pointerGen 指针里的世代号（调用方已读过指针）
     * @param loader 读正文的闭包（只在 gen 变化或缓存为空时执行）
     * @return 可用的快照
     */
    public synchronized Snapshot get(long pointerGen, Supplier<byte[]> loader) {
        Objects.requireNonNull(loader, "loader must not be null");
        Instant now = Instant.now(clock);
        Snapshot current = snapshot;
        if (current != null && current.gen() == pointerGen) {
            if (current.isFresh(now, ttlSeconds)) {
                return current;
            }
            // 同 gen：内容不会变，只续期（1 次判定，不重读正文）。
            snapshot = new Snapshot(current.bytes(), current.etag(), current.gen(), now);
            return snapshot;
        }
        byte[] bytes = loader.get();
        if (bytes == null) {
            throw new IllegalStateException("plugin index body is missing for generation " + pointerGen);
        }
        snapshot = new Snapshot(bytes, PluginMarketContract.deriveEtag(pointerGen), pointerGen, now);
        return snapshot;
    }

    /** 测试与"刚切换指针"时使用：直接放入一份正文。 */
    public synchronized void put(byte[] bytes, long gen) {
        Objects.requireNonNull(bytes, "bytes must not be null");
        snapshot = new Snapshot(bytes, PluginMarketContract.deriveEtag(gen), gen, Instant.now(clock));
    }

    /** 清空（回退指针或运维处置时使用）。 */
    public synchronized void invalidate() {
        snapshot = null;
    }

    /** 当前缓存的世代号；无缓存为 {@link java.util.OptionalLong#empty()}。 */
    public java.util.OptionalLong cachedGeneration() {
        Snapshot current = snapshot;
        return current == null ? java.util.OptionalLong.empty() : java.util.OptionalLong.of(current.gen());
    }
}
