package com.scb.dshhub.dto;

/**
 * {@code GET /api/v1/reviews/{id}/plugin-version} 的响应体。
 *
 * <p>与技能侧 {@code ReviewSkillDetailResponse} 同构：<b>不内联扫描证据</b>。扫描结论的唯一
 * HTTP 面是审计接口（{@code /versions/{version}/security-audit}），审核详情只保留一个
 * 派生状态供"可见性变更"这一支使用——那一支的审批前提就是"该次变更绑定的扫描已通过"，
 * 审核人必须能看见它，否则 409 无从解释。
 *
 * @param packageName 包名
 * @param version 版本号
 * @param tarballSha512 制品指纹；npm/git 直上来源为 {@code null}
 * @param versionId 版本 id
 * @param visibilityChange 可见性变更单的扫描状态；普通版本审核为 {@code null}
 */
public record PluginVersionReview(String packageName,
                                  String version,
                                  String tarballSha512,
                                  Long versionId,
                                  VisibilityChange visibilityChange) {

    /**
     * 可见性变更上下文。
     *
     * @param previousVisibility 变更前的可见范围
     * @param requestedVisibility 申请的目标可见范围
     * @param scanStatus {@code PENDING} / {@code PASSED} / {@code FAILED}
     * @param scanPassed 是否已可批准（与技能侧 {@code scanPassed} 同义）
     */
    public record VisibilityChange(String previousVisibility,
                                   String requestedVisibility,
                                   String scanStatus,
                                   boolean scanPassed) {
    }
}
