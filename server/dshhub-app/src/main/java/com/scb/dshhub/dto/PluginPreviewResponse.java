package com.scb.dshhub.dto;

import java.util.List;
import java.util.Map;

/**
 * {@code POST /api/v1|/api/web/plugins/preview} 的 200 载荷（决策定稿 §二）。
 *
 * <p>这是「预检报告」，不是「操作失败」：{@code ok=false} 依旧 200，
 * 失败原因用稳定 {@code errorCode} 表达（目前只有 git 侧会产生），前端按唯一错误码映射取文案。
 *
 * <p>{@code fileId} 是不透明的裸对象键，客户端只负责原样回传，<b>不解析、不拼接</b>。
 * 服务端也不会把它写进日志、审计或错误体（决策定稿 §四「不外溢」）。
 *
 * @param fileId            受理凭据；{@code ok=false} 时为 {@code null}
 * @param warnings          需要用户确认的提示（{@code confirmWarnings}）；无提示时空数组
 * @param checks            git 侧的连接检查报告；zip 侧为空对象
 * @param resolved          git 侧解析出的默认分支与 commit；zip 侧为 {@code null}
 * @param errorCode         {@code ok=false} 时的稳定错误码
 */
public record PluginPreviewResponse(String fileId,
                                    String sha512,
                                    String packageName,
                                    String version,
                                    String sourceType,
                                    int entryCount,
                                    long uncompressedBytes,
                                    List<String> warnings,
                                    boolean ok,
                                    Map<String, Boolean> checks,
                                    Resolved resolved,
                                    String errorCode,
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
        checks = checks == null ? Map.of() : Map.copyOf(checks);
    }
}
