package com.scb.dshhub.domain.review;

/**
 * 审核任务的“申请事项”。
 *
 * <p>提交时确定并随任务落库（{@code review_task.review_kind}），读取端不再按当时的已发布版本
 * 临时推导：推导结果会随后续发布、撤回或数据补录而漂移，而申请事项是提交那一刻的事实。
 * 事项与主体类型正交：技能与插件都可能是 {@link #FIRST_PUBLISH}、{@link #VERSION_UPDATE}
 * 或 {@link #VISIBILITY_CHANGE}。
 */
public enum ReviewKind {
    /** 该主体（技能或插件）尚无已发布版本时的提交。 */
    FIRST_PUBLISH,
    /** 该主体已有已发布版本时的版本提交。 */
    VERSION_UPDATE,
    /** 不携带新版本、只申请扩大可见范围的独立任务。 */
    VISIBILITY_CHANGE,
    /** 头像替换或移除。 */
    AVATAR_CHANGE,
    /** 套装版本发布。 */
    SUITE_PUBLISH;

    /** 版本提交的事项：有已发布基线即版本更新，否则首次发布。 */
    public static ReviewKind forVersionSubmission(boolean hasPublishedBaseline) {
        return hasPublishedBaseline ? VERSION_UPDATE : FIRST_PUBLISH;
    }
}
