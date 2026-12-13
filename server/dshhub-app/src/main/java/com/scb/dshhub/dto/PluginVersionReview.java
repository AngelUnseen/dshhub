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
 * @param sourceFingerprint 源码内容指纹（{@code sha256:} 前缀）；服务端构建过的版本才有。
 *                  审核员据此核对「我看的这份源码」与「那份产物」是同一次提交
 * @param builderImageDigest 构建所用镜像 digest；部署侧未上报时为 {@code null}
 * @param buildPackageManager 构建用的包管理器（{@code bun} / {@code npm}）；未构建为 {@code null}
 */
public record PluginVersionReview(String packageName,
                                  String version,
                                  String tarballSha512,
                                  Long versionId,
                                  VisibilityChange visibilityChange,
                                  String sourceFingerprint,
                                  String builderImageDigest,
                                  String buildPackageManager) {

    /** 未构建版本的形态；保留是为了让既有调用方与夹具不必补齐三个构建字段。 */
    public PluginVersionReview(String packageName, String version, String tarballSha512,
                               Long versionId, VisibilityChange visibilityChange) {
        this(packageName, version, tarballSha512, versionId, visibilityChange, null, null, null);
    }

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
