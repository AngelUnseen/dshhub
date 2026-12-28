package com.scb.dshhub.domain.plugin.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 状态行认领与收尾的语义（设计裁决 D2）。
 *
 * <p>三条断言各自对应一个真实故障：
 * <ol>
 *   <li>{@code builtGen} 必须取<b>认领时</b>的 gen——用当前 gen 会把"构建期间又标脏"的那一代
 *       误记为已构建，那一代的内容就永远不会被发布；</li>
 *   <li>认领之后的标脏必须让 {@code dirty} 保持 true，worker 才会在同一轮立即再跑；</li>
 *   <li>构建失败时 {@code current_key} 与 {@code built_gen} 一律不动——否则 {@code /dsh/index.json}
 *       会从"上一版可用索引"退化成 404。</li>
 * </ol>
 */
class PluginIndexStateBuildCompletionTest {

    private static final Instant T0 = Instant.parse("2026-11-25T10:00:00Z");

    @Test
    @DisplayName("markBuilt：builtGen 取认领时的 gen，并清空租约、置 dirty=false")
    void marksBuiltWithTheClaimedGeneration() {
        PluginIndexState state = PluginIndexState.seeded();
        state.claim(1L, T0.plus(Duration.ofMinutes(2)), "worker-a");

        state.markBuilt(1L, T0, "plugin-index/v0000000001.json", "\"dsh-gen-1\"", 128, T0.plusSeconds(1), null);

        assertThat(state.isDirty()).isFalse();
        assertThat(state.getBuiltGen()).isEqualTo(1L);
        assertThat(state.getGen()).isEqualTo(1L);
        assertThat(state.getCurrentKey()).isEqualTo("plugin-index/v0000000001.json");
        assertThat(state.getLeaseUntil()).isNull();
        assertThat(state.getLeaseOwner()).isNull();
        assertThat(state.getLastError()).isNull();
    }

    @Test
    @DisplayName("构建期间的标脏：markBuilt 后 dirty 仍为 true（同轮再跑一次）")
    void keepsDirtyWhenMarkedDuringTheBuild() {
        PluginIndexState state = PluginIndexState.seeded();
        state.claim(1L, T0.plus(Duration.ofMinutes(2)), "worker-a");
        // 认领之后、发布之前又发生了一次可见性变化。
        state.markDirty(T0.plusSeconds(5));

        state.markBuilt(1L, T0, "plugin-index/v0000000001.json", "\"dsh-gen-1\"", 128, T0.plusSeconds(6), null);

        assertThat(state.isDirty()).isTrue();
        assertThat(state.getBuiltGen()).isEqualTo(1L);
    }

    @Test
    @DisplayName("认领之前的标脏已被这一代覆盖：dirty=false")
    void clearsDirtyMarkedBeforeTheClaim() {
        PluginIndexState state = PluginIndexState.seeded();
        state.markDirty(T0.minusSeconds(30));
        state.claim(1L, T0.plus(Duration.ofMinutes(2)), "worker-a");

        state.markBuilt(1L, T0, "plugin-index/v0000000001.json", "\"dsh-gen-1\"", 128, T0.plusSeconds(1), null);

        assertThat(state.isDirty()).isFalse();
    }

    @Test
    @DisplayName("构建失败：指针与 built_gen 不动、dirty 保持、last_error 记录首条")
    void keepsThePreviousIndexOnFailure() {
        PluginIndexState state = PluginIndexState.seeded();
        state.claim(1L, T0.plus(Duration.ofMinutes(2)), "worker-a");
        state.markBuilt(1L, T0, "plugin-index/v0000000001.json", "\"dsh-gen-1\"", 128, T0.plusSeconds(1), null);

        state.claim(2L, T0.plusSeconds(10), "worker-a");
        state.releaseWithError(T0.plusSeconds(10), "V16: 分发来源无法确定");

        assertThat(state.getCurrentKey()).isEqualTo("plugin-index/v0000000001.json");
        assertThat(state.getBuiltGen()).isEqualTo(1L);
        assertThat(state.isDirty()).isTrue();
        assertThat(state.getLastError()).isEqualTo("V16: 分发来源无法确定");
        assertThat(state.getLeaseUntil()).isNull();
        assertThat(state.getGen()).isEqualTo(2L);
    }

    @Test
    @DisplayName("claim 必须让 gen 前进，且 owner 不可为空")
    void rejectsInvalidClaims() {
        PluginIndexState state = PluginIndexState.seeded();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> state.claim(0L, T0, "worker-a"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> state.claim(1L, T0, " "));
        state.claim(1L, T0.plus(Duration.ofMinutes(2)), "worker-a");
        assertThat(state.getLeaseUntil()).isEqualTo(T0.plus(Duration.ofMinutes(2)));
    }
}
