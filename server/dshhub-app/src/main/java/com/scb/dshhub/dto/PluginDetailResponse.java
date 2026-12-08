package com.scb.dshhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * {@code GET /api/v1/plugins/{namespace}/{slug}} 的响应体（design §7.2.1、§7.3）。
 *
 * <p>字段口径与技能侧 {@link SkillDetailResponse} 对齐：<b>共同字段按技能侧次序逐位排列</b>
 * （身份 → 可见性/状态 → 计数 → 隐藏 → 空间 → 标签 → 管理权 → 版本三件套 → 驳回意见 → 口径 →
 * 图标 → 只读 → 插件独有块 → {@code webUrl}），插件独有的安装与 Git 来源字段作为一整块收尾。
 * 作者身份下发 {@code ownerId} + {@code ownerDisplayName}（不预先渲染"作者是谁"这类展示串），
 * <b>不内联版本历史</b>——版本列表由 {@code GET /{namespace}/{slug}/versions} 单独提供。
 *
 * <p>其余不能违反的口径：
 * <ol>
 *   <li>安装提示词<b>不由服务端下发</b>：响应只给 {@code packageName} 与版本，整句由前端组装
 *       （句中版本取自 {@code publishedVersion.version} 这一个字段，天然唯一）；</li>
 *   <li>可见范围只由 {@code visibility} 一个字段表达，与技能侧同口径——插件没有「空间是否公开」
 *       这一维，不为它另发字段或状态文案；</li>
 *   <li>{@code activeAvatarId} 只在内部 DTO 上出现，响应下发的是由控制器按它查图标存储换来的
 *       绝对 {@code avatarUrl}（与技能侧 {@code activeAvatarId} → {@code avatarUrl} 同一分工）。</li>
 * </ol>
 *
 * <p>不下发任何披露字段（裁决 / 能力 / 红线 / 证据 / 摘要 / 免责）：用户侧本期不展示披露。
 *
 * <p>本记录由控制器装配：{@code PluginQueryService#getPluginDetail} 返回的是
 * {@code PluginQueryService.PluginDetailDTO}（不含标签与 {@code webUrl}），控制器再按 {@code id}
 * 调 {@code PluginLabelAppService#listPluginLabelsByPluginId} 填入标签、按 namespace / slug 拼
 * {@code webUrl}——与技能侧 {@code SkillController#getSkillDetail} 同一分工。
 *
 * @param id 插件 id；控制器用它取标签，前端可忽略
 * @param slug 插件 slug
 * @param displayName 展示名（单语）；为空时前端回落 {@code packageName}
 * @param ownerId 作者用户 id；与技能侧同义，前端据此判定"是不是我自己的"
 * @param ownerDisplayName 作者展示名（由 {@code ownerId} 回查用户账号）；账号缺失为 {@code null}
 * @param summary 一句话简介（单语）；可为 {@code null}
 * @param visibility 可见范围（{@code PUBLIC} / {@code NAMESPACE_ONLY} / {@code PRIVATE}）
 * @param status 插件状态码（{@code ACTIVE} / {@code ARCHIVED}）；与技能侧同为字符串，契约不绑定领域枚举
 * @param promptCopyCount 提示词复制次数（与市场卡片、「我的插件」同源同字段）；与技能侧计数同为包装类型
 * @param hidden 是否被平台隐藏
 * @param namespace 空间 slug
 * @param labels 已挂载标签；由控制器装配响应时填入
 * @param canManageLifecycle 调用方能否管理该插件的生命周期（改可见性、撤版本等）；作者已不在该 TEAM 空间时恒为 {@code false}
 * @param headlineVersion 页面应当展示的版本：{@code PUBLISHED} 口径下等于 {@code publishedVersion}，
 *        {@code OWNER_PREVIEW} 口径下等于 {@code ownerPreviewVersion}。与技能侧同名字段同义——
 *        前端只读这一个字段决定"当前展示哪一版"，不必自己按口径拼
 * @param publishedVersion 最新已上架版本快照；未上架为 {@code null}。与技能侧同用
 *        {@link PluginLifecycleVersionResponse}
 * @param ownerPreviewVersion 作者预览的版本快照（{@code version} / {@code status} 与
 *        {@code headlineVersion} 同一份）；{@code PUBLISHED} 口径下恒为 {@code null}
 * @param ownerPreviewReviewComment 作者预览版本的审核驳回意见；未驳回为 {@code null}。
 *        与技能侧同名字段同源（审核任务上的 {@code reviewComment}），前端按纯文本展示
 * @param resolutionMode 本次响应的解析口径：{@code PUBLISHED}（已上架）或 {@code OWNER_PREVIEW}（作者看自己的未上架插件）。
 *        与技能侧同为字符串，契约不绑定枚举——前端按字面量比较，新增口径不必改契约
 * @param avatarUrl 图标绝对 URL；无图标为 {@code null}（前端用首字母占位）
 * @param ownerReadOnly 作者本人是否已不在该 TEAM 空间（只能查看、不能修改）；
 *        与技能侧同名字段同义，前端据此显示只读提示条
 * @param packageName npm 包名
 * @param npmRegistry npm registry of the published version — the install prompt must pass it as
 *        {@code --registry} (internal-source packages are not installable without it); null when unpublished
 * @param gitUrl Git 来源最新上架版本的规范化仓库地址；非 Git 来源为 {@code null}
 * @param gitCommit Git 来源最新上架版本锁定的默认分支 HEAD commit；非 Git 来源为 {@code null}
 * @param manualInstallCommand 当前受限版本的手工安装命令
 * @param webUrl 插件详情页绝对 URL
 */
public record PluginDetailResponse(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
                                   String slug,
                                   String displayName,
                                   String ownerId,
                                   String ownerDisplayName,
                                   String summary,
                                   String visibility,
                                   String status,
                                   Long promptCopyCount,
                                   boolean hidden,
                                   String namespace,
                                   List<LabelDto> labels,
                                   boolean canManageLifecycle,
                                   PluginLifecycleVersionResponse headlineVersion,
                                   PluginLifecycleVersionResponse publishedVersion,
                                   PluginLifecycleVersionResponse ownerPreviewVersion,
                                   String ownerPreviewReviewComment,
                                   String resolutionMode,
                                   @Schema(format = "uri", nullable = true,
                                           description = "Absolute icon URL, or null when the plugin has no icon")
                                   String avatarUrl,
                                   boolean ownerReadOnly,
                                   String packageName,
                                   String npmRegistry,
                                   String gitUrl,
                                   String gitCommit,
                                   String manualInstallCommand,
                                   @Schema(format = "uri", nullable = true,
                                           description = "Absolute public plugin page URL, or null when no trusted"
                                                   + " public website is configured")
                                   String webUrl) {
}
