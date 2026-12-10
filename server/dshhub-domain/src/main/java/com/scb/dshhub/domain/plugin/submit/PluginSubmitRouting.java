package com.scb.dshhub.domain.plugin.submit;

import com.scb.dshhub.domain.plugin.PluginVisibility;

/**
 * 扫描通过后的分流判定：是否需要人工审核。
 *
 * <p>口径与技能侧 {@code SkillPublishService} 逐字一致：<b>只由可见范围决定</b>。
 * {@code PUBLIC} / {@code NAMESPACE_ONLY} 需要审核，版本停在 {@code PENDING_REVIEW}，
 * 制品只在暂存区；{@code PRIVATE} 免审，版本停在 {@code UPLOADED}，由作者显式确认发布
 * （与技能侧 {@code confirm-publish} 同构）。
 *
 * <p>刻意<b>不看空间类型与成员数</b>：技能侧在同一份空间模型下用的就是可见性规则。
 * 按空间判定会让「团队空间里的私有插件」被误送审，同时让「个人空间里的公开插件」绕过审核——
 * 两个方向都与技能侧相反。
 *
 * <p>{@code SUPER_ADMIN} 直发不在这里表达：它是提交人身份，不是可见范围的性质，
 * 由 {@code PluginVersion#isAutoPublish()} 在扫描完成时叠加。
 */
public final class PluginSubmitRouting {

    private PluginSubmitRouting() {
    }

    /** 与技能侧 {@code SkillPublishService} 的 {@code visibility != PRIVATE} 同一条判据。 */
    public static boolean requiresReview(PluginVisibility visibility) {
        if (visibility == null) {
            throw new IllegalArgumentException("visibility must not be null");
        }
        return visibility != PluginVisibility.PRIVATE;
    }
}
