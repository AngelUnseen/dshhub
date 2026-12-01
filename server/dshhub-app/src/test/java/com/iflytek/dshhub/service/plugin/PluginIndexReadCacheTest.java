package com.iflytek.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.dshhub.domain.plugin.PluginMarketContract;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 只读缓存的两条语义（design §4.4）。
 *
 * <ol>
 *   <li>指针 {@code gen} 变化 → 必须重读正文；</li>
 *   <li>{@code gen} 未变但 TTL 过期 → 只续期，<b>不</b>重读正文（内容寻址语义下同 gen 字节不会变）。</li>
 * </ol>
 * 第 2 条不是优化：DSH 每 60s 拉一次，若每次续期都搬几 MB，读路径就变成了对象存储的压测。
 */
class PluginIndexReadCacheTest {

    private static final byte[] BODY = "{\"format\":1}".getBytes(StandardCharsets.UTF_8);

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-25T10:00:00Z"));

    @Test
    @DisplayName("首次读取加载正文，TTL 内命中不再加载")
    void loadsOnceWithinTtl() {
        PluginIndexReadCache cache = new PluginIndexReadCache(clock, 60);
        AtomicInteger loads = new AtomicInteger();

        PluginIndexReadCache.Snapshot first = cache.get(1L, () -> {
            loads.incrementAndGet();
            return BODY;
        });
        PluginIndexReadCache.Snapshot second = cache.get(1L, () -> {
            loads.incrementAndGet();
            return BODY;
        });

        assertThat(loads.get()).isEqualTo(1);
        assertThat(second).isSameAs(first);
        assertThat(first.etag()).isEqualTo(PluginMarketContract.deriveEtag(1L));
        assertThat(first.gen()).isEqualTo(1L);
    }

    @Test
    @DisplayName("指针 gen 变化 → 重读正文并换 ETag")
    void reloadsWhenGenerationChanges() {
        PluginIndexReadCache cache = new PluginIndexReadCache(clock, 60);
        cache.get(1L, () -> BODY);

        byte[] newer = "{\"format\":1,\"gen\":2}".getBytes(StandardCharsets.UTF_8);
        PluginIndexReadCache.Snapshot snapshot = cache.get(2L, () -> newer);

        assertThat(snapshot.gen()).isEqualTo(2L);
        assertThat(snapshot.bytes()).isEqualTo(newer);
        assertThat(snapshot.etag()).isEqualTo(PluginMarketContract.deriveEtag(2L));
    }

    @Test
    @DisplayName("同 gen 但 TTL 过期 → 只续期，不重读正文")
    void refreshesTtlWithoutReloadingBody() {
        PluginIndexReadCache cache = new PluginIndexReadCache(clock, 60);
        cache.get(1L, () -> BODY);
        AtomicInteger reloads = new AtomicInteger();

        clock.advance(Duration.ofSeconds(61));
        PluginIndexReadCache.Snapshot refreshed = cache.get(1L, () -> {
            reloads.incrementAndGet();
            return BODY;
        });

        assertThat(reloads.get()).isZero();
        assertThat(refreshed.bytes()).isEqualTo(BODY);
        // 续期之后又能在新的 TTL 窗口内命中。
        clock.advance(Duration.ofSeconds(30));
        cache.get(1L, () -> {
            reloads.incrementAndGet();
            return BODY;
        });
        assertThat(reloads.get()).isZero();
    }

    @Test
    @DisplayName("invalidate 后下一次读取重新加载")
    void reloadsAfterInvalidation() {
        PluginIndexReadCache cache = new PluginIndexReadCache(clock, 60);
        cache.get(1L, () -> BODY);
        cache.invalidate();
        AtomicInteger reloads = new AtomicInteger();

        cache.get(1L, () -> {
            reloads.incrementAndGet();
            return BODY;
        });

        assertThat(reloads.get()).isEqualTo(1);
        assertThat(cache.cachedGeneration()).hasValue(1L);
    }

    /** 可前进的时钟：避免测试里 sleep。 */
    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant start) {
            this.instant = start;
        }

        private void advance(Duration duration) {
            this.instant = this.instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
