package com.scb.dshhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * 版本列表的一行；与技能侧 {@link SkillVersionResponse} 同形。
 *
 * <p>两侧的差异只有两处，都是插件侧固有事实，不是形状漂移：
 * <ul>
 *   <li>{@code totalSize} 可空——npm / git 来源没有暂存的 tarball，技能侧则恒有包体；</li>
 *   <li>多出 {@code enginesDsh} 与 {@code sourceType}，PRD 要求版本行给出"来源只写 npm / git"。</li>
 * </ul>
 *
 * <p>不再下发 {@code yanked} / {@code latest}：状态已在 {@code status} 里，当前版本由详情响应的
 * {@code publishedVersion} 比对得出——与技能侧"用 headlineVersion 比对"同一做法，避免同一事实
 * 有两个来源。
 *
 * <p>不含安装提示词、安装文档路径、registry 域名或仓库主机：这些仍只在详情响应里给出。
 *
 * @param id 版本行 id；前端用它请求版本级文件与生命周期操作
 * @param version 精确版本号
 * @param status 版本状态（与技能侧共同的八个状态 + 插件代发的 {@code PUBLISHING} / {@code PUBLISH_FAILED}）
 * @param changelog 版本说明；未填写为 {@code null}
 * @param publishedAt 上架时间；未上架为 {@code null}
 * @param totalSize 包体字节数；npm / git 来源为 {@code null}
 * @param fileCount 包内文件数，与技能侧同名义字段同义（版本行展示「N 个文件」）
 * @param enginesDsh 声明的 DSH 版本约束；未声明为 {@code null}
 * @param sourceType 只写 {@code npm} 或 {@code git}
 */
public record PluginVersionResponse(
        Long id,
        String version,
        String status,
        @Schema(nullable = true) String changelog,
        @Schema(nullable = true) Instant publishedAt,
        @Schema(nullable = true) Long totalSize,
        @Schema(nullable = true) Integer fileCount,
        @Schema(nullable = true) String enginesDsh,
        @Schema(nullable = true) String sourceType) {
}
