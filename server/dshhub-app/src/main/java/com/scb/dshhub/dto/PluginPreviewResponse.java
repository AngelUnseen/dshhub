package com.scb.dshhub.dto;

import java.util.List;

/**
 * {@code POST /api/v1|/api/web/plugins/preview} 的 200 载荷（决策定稿 §二）。
 *
 * <p>与技能侧预检同形：<b>只有一种成功形态</b>。检查不通过一律走 4xx/5xx 异常
 * （git 的 {@code PLUGIN_GIT_*} 一族由 {@code GitErrors} 决定状态码），
 * 不再用 {@code ok=false} 把失败包装成 200，也不在成功体里携带 {@code checks}/{@code errorCode}。
 *
 * <p>{@code fileId} 是不透明的裸对象键，客户端只负责原样回传，<b>不解析、不拼接</b>。
 * 服务端也不会把它写进日志、审计或错误体（决策定稿 §四「不外溢」）。
 *
 * @param fileId            受理凭据
 * @param warnings          需要用户确认的提示（{@code confirmWarnings}）；无提示时空数组
 * @param resolved          git 侧解析出的默认分支与 commit；zip 侧为 {@code null}
 */
public record PluginPreviewResponse(String fileId,
                                    String sha512,
                                    String packageName,
                                    String version,
                                    String sourceType,
                                    int entryCount,
                                    long uncompressedBytes,
                                    List<String> warnings,
                                    Resolved resolved,
                                    Presentation presentation) {

    /** 版本指纹：分支 + commit 一起构成，单独一个都不够定位。 */
    public record Resolved(String branch, String commit) {
    }

    /**
     * 包内自带的展示信息，供发布页预填。
     *
     * <p>三者都可能有 {@code null}：{@code package.json} 没写 {@code description}、
     * {@code dsh.displayName}、{@code dsh.overview}，且包里没有 README 时就没有可填的默认值。
     * 它们只是<b>建议值</b>，用户可以在发布页改写。
     *
     * @param displayName      展示名：{@code dsh.displayName} 优先，回落包名
     * @param shortDescription 一句话简介：{@code package.json} 的 {@code description}
     * @param overview         详细概览：{@code dsh.overview} 优先，回落 README 正文（已截断）
     */
    public record Presentation(String displayName, String shortDescription, String overview) {
    }

    public PluginPreviewResponse {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
