package com.iflytek.dshhub.domain.plugin;

import com.iflytek.dshhub.domain.namespace.NamespaceStatus;
import com.iflytek.dshhub.domain.namespace.NamespaceType;

/**
 * 插件提交能力开关的**唯一判定入口**（design §7.2 提交入口可用性表，tasks.md T04）。
 *
 * <p>三处入口（{@code /plugins} 页头、{@code /dashboard/plugins} 页头、命名空间插件 tab）、
 * 提交页的空间选择器、{@code GET /api/v1/plugins/submit-capabilities}、以及
 * {@code POST /api/v1/plugins/submissions} 的同步第一段校验，全部只调这里，
 * 以保证「入口置灰」与「接口 403」用的是同一判定——不会出现置灰了但接口能过，或反之。
 *
 * <p>判定优先级（顺序不可调换，且任何分支都<b>不得默认 true</b>）：
 * <ol>
 *   <li>全局止血开关关闭 → {@code publishDisabled}（运维止血优先于一切，团队空间也是它）；</li>
 *   <li>团队空间且团队提交开关关闭 → {@code reviewNotReady}（P0 出口「审核将在治理阶段开放」）；</li>
 *   <li>空间状态不是 {@code ACTIVE} → {@code spaceNotEnabled}（冻结/归档空间不可提交）；</li>
 *   <li>其余 → 可用，{@code reasonCode} 为 {@code null}。</li>
 * </ol>
 *
 * <p>{@code reasonCode} 的取值是**协议值**：前端按
 * {@code plugin.submit.capability.disabled.{reasonCode}} 取文案，不认识的值降级为通用文案。
 * 因此这里是前端唯一的数据来源，前端不得自建分期常量。
 */
public final class PluginSubmitCapabilityRules {

    /** 全局止血关闭（{@code DSHHUB_PLUGIN_PUBLISH_ENABLED=false}）。 */
    public static final String REASON_PUBLISH_DISABLED = "publishDisabled";

    /** 团队空间提交尚未开放（{@code DSHHUB_PLUGIN_TEAM_SPACE_SUBMIT_ENABLED=false}）。 */
    public static final String REASON_REVIEW_NOT_READY = "reviewNotReady";

    /** 空间本身不在 {@code ACTIVE}（冻结 / 归档）。 */
    public static final String REASON_SPACE_NOT_ENABLED = "spaceNotEnabled";

    /** 空间对外呈现的类别（design §7.2 契约里 {@code kind} 只有这两个值）。 */
    public static final String KIND_PERSONAL = "PERSONAL";

    /** 同上。 */
    public static final String KIND_TEAM = "TEAM";

    private PluginSubmitCapabilityRules() {
    }

    /**
     * 单个空间的提交可用性。
     *
     * @param type                    空间类型；{@code null} 视为非团队（仍受状态约束）
     * @param status                  空间状态；{@code null} 视为非 {@code ACTIVE}（fail-closed）
     * @param globalPublishEnabled    全局止血开关
     * @param teamSpaceSubmitEnabled  团队空间提交开关
     */
    public static Capability evaluate(NamespaceType type,
                                      NamespaceStatus status,
                                      boolean globalPublishEnabled,
                                      boolean teamSpaceSubmitEnabled) {
        if (!globalPublishEnabled) {
            return Capability.blocked(REASON_PUBLISH_DISABLED);
        }
        if (isTeam(type) && !teamSpaceSubmitEnabled) {
            return Capability.blocked(REASON_REVIEW_NOT_READY);
        }
        if (status != NamespaceStatus.ACTIVE) {
            return Capability.blocked(REASON_SPACE_NOT_ENABLED);
        }
        return Capability.allowed();
    }

    /**
     * 空间侧的「是否开放提交」——只回答空间维度，不看全局止血开关。
     *
     * <p>{@code GET /namespaces/{slug}}、{@code GET /namespaces}、{@code GET /me/namespaces}
     * 下发的只读字段 {@code pluginSubmitEnabled} 取这个值，保证三处同源。
     */
    public static boolean spaceLevelEnabled(NamespaceType type,
                                            NamespaceStatus status,
                                            boolean teamSpaceSubmitEnabled) {
        if (isTeam(type) && !teamSpaceSubmitEnabled) {
            return false;
        }
        return status == NamespaceStatus.ACTIVE;
    }

    /** 只有 {@code TEAM} 受团队提交开关约束；{@code GLOBAL}（个人空间）恒不受其影响。 */
    public static boolean isTeam(NamespaceType type) {
        return type == NamespaceType.TEAM;
    }

    /** 契约里的 {@code kind}：{@code TEAM} → {@code TEAM}，其余（个人空间）→ {@code PERSONAL}。 */
    public static String kindOf(NamespaceType type) {
        return isTeam(type) ? KIND_TEAM : KIND_PERSONAL;
    }

    /** 一个空间的判定结果；{@code available=false} 时 {@code reasonCode} 必定非空。 */
    public record Capability(boolean available, String reasonCode) {

        public Capability {
            if (!available && (reasonCode == null || reasonCode.isBlank())) {
                throw new IllegalArgumentException("a disabled capability must carry a reasonCode");
            }
            if (available && reasonCode != null) {
                throw new IllegalArgumentException("an available capability must not carry a reasonCode");
            }
        }

        public static Capability allowed() {
            return new Capability(true, null);
        }

        public static Capability blocked(String reasonCode) {
            return new Capability(false, reasonCode);
        }
    }
}
