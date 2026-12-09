package com.scb.dshhub.domain.plugin.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 预检行与 TTL 的语义断言（决策定稿 §四 / §五）。 */
class PluginPreviewTest {

    private static final Instant CREATED_AT = Instant.parse("2026-12-08T10:00:00Z");

    private static PluginPreview preview(Instant expiresAt) {
        return PluginPreview.newPreview("user-1", 7L, PluginPreviewSourceType.ZIP, "sha",
                1024L, "my-plugin", "1.0.0", "plugin/preview/uuid/package.tgz",
                null, null, "{}", CREATED_AT, expiresAt);
    }

    /** 缺配置或配成非正值时必须兜底：否则 expires_at 落在过去，写进去就能被回收。 */
    @Test
    void configFallsBackToDefaultsForMissingOrNonPositiveTtl() {
        PluginPreviewConfig defaults = PluginPreviewConfig.defaults();
        assertEquals(Duration.ofHours(1), defaults.zipTtl());
        assertEquals(Duration.ofHours(2), defaults.gitTtl());

        PluginPreviewConfig nulls = new PluginPreviewConfig((Duration) null, (Duration) null);
        assertEquals(Duration.ofHours(1), nulls.zipTtl());
        assertEquals(Duration.ofHours(2), nulls.gitTtl());

        PluginPreviewConfig zeros = new PluginPreviewConfig(Duration.ZERO, Duration.ofMinutes(-5));
        assertEquals(Duration.ofHours(1), zeros.zipTtl());
        assertEquals(Duration.ofHours(2), zeros.gitTtl());
    }

    @Test
    void ttlIsSelectedBySourceType() {
        PluginPreviewConfig config = new PluginPreviewConfig(Duration.ofMinutes(30), Duration.ofMinutes(90));
        assertEquals(Duration.ofMinutes(30), config.ttlFor(PluginPreviewSourceType.ZIP));
        assertEquals(Duration.ofMinutes(90), config.ttlFor(PluginPreviewSourceType.GIT));
    }

    /** 归属是 actor 与 namespace 同时命中，任一不同都算越权。 */
    @Test
    void ownershipRequiresBothActorAndNamespace() {
        PluginPreview preview = preview(CREATED_AT.plusSeconds(3600));
        assertTrue(preview.isOwnedBy("user-1", 7L));
        assertFalse(preview.isOwnedBy("user-2", 7L));
        assertFalse(preview.isOwnedBy("user-1", 8L));
        assertFalse(preview.isOwnedBy(null, 7L));
    }

    /** 边界取闭区间：expires_at 时刻本身已算过期，清理与 publish 用同一口径。 */
    @Test
    void expiryIsInclusiveAtTheBoundary() {
        Instant expiresAt = CREATED_AT.plusSeconds(3600);
        PluginPreview preview = preview(expiresAt);
        assertFalse(preview.isExpiredAt(expiresAt.minusSeconds(1)));
        assertTrue(preview.isExpiredAt(expiresAt));
        assertTrue(preview.isExpiredAt(expiresAt.plusSeconds(1)));
    }

    @Test
    void sourceTypeRoundTripsThroughDbValue() {
        assertEquals(PluginPreviewSourceType.ZIP, PluginPreviewSourceType.fromDbValue("zip"));
        assertEquals(PluginPreviewSourceType.GIT, PluginPreviewSourceType.fromDbValue("git"));
    }
}
