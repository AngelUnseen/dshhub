package com.scb.dshhub.dto;

import java.util.List;

/**
 * {@code GET /api/v1/plugins/{namespace}/{slug}} 的响应体（design §7.2.1、§7.3）。
 *
 * <p>字段口径与技能侧 {@link SkillDetailResponse} 对齐：<b>作者身份下发 {@code ownerId} +
 * {@code ownerDisplayName}</b>（不预先渲染"作者是谁"这类展示串），<b>不内联版本历史</b>——
 * 版本列表由 {@code GET /{namespace}/{slug}/versions} 单独提供，与技能侧
 * {@code GET /skills/{namespace}/{slug}/versions} 同形。
 *
 * <p>其余不能违反的口径：
 * <ol>
 *   <li>{@code installPrompt} <b>只有一个</b>：句中两处版本由服务端同一个变量拼两次，
 *       逐字符相等且等于构造响应那一刻的最新 {@code PUBLISHED} 版本；前端不得拼、不得替换；</li>
 *   <li>{@code visibility} 与 {@code namespaceIsPublic} <b>成对下发</b>：只给一个必然渲染错
 *       （{@code PUBLIC} 落私有空间仍是"上架但不进索引"）。</li>
 * </ol>
 *
 * <p>不下发任何披露字段（裁决 / 能力 / 红线 / 证据 / 摘要 / 免责）：用户侧本期不展示披露。
 *
 * <p>{@code labels} 不由查询服务产出：控制器解析完资源后按 {@code id} 调
 * {@code PluginLabelAppService#listPluginLabelsByPluginId} 填入（{@link #withLabels}），
 * 与技能侧 {@code SkillController#getSkillDetail} 同一分工——标签是资源的挂载关系，
 * 不是详情投影的一部分，放在控制器装配处才能和标签接口共用同一个应用服务。
 *
 * @param id 插件 id；控制器用它取标签，前端可忽略
 * @param namespace 空间 slug
 * @param slug 插件 slug
 * @param packageName npm 包名
 * @param displayName 展示名（单语）；为空时前端回落 {@code packageName}
 * @param summary 一句话简介（单语）；可为 {@code null}
 * @param iconUrl 图标绝对 URL；无图标为 {@code null}（前端用首字母占位）
 * @param ownerId 作者用户 id；与技能侧同义，前端据此判定"是不是我自己的"
 * @param ownerDisplayName 作者展示名（由 {@code ownerId} 回查用户账号）；账号缺失为 {@code null}
 * @param webUrl 插件详情页绝对 URL
 * @param visibility 可见范围（{@code PUBLIC} / {@code NAMESPACE_ONLY} / {@code PRIVATE}）
 * @param namespaceIsPublic 所属空间是否公开（v1 口径：空间 {@code ACTIVE}）
 * @param statusKey 状态文案 i18n key（由 {@code PluginVisibilityPolicy} 决定）
 * @param noticeKey 稳定说明句 i18n key；完全公开时为 {@code null}
 * @param promptCopyCount 提示词复制次数（与市场卡片、「我的插件」同源同字段）
 * @param latestVersion 当前最新已上架版本
 * @param installPrompt 服务端渲染好的整句安装提示词
 * @param npmRegistry npm registry resolved for the current restricted version
 * @param gitUrl Git 来源最新上架版本的规范化仓库地址；非 Git 来源为 {@code null}
 * @param gitCommit Git 来源最新上架版本锁定的默认分支 HEAD commit；非 Git 来源为 {@code null}
 * @param gitBranch Git 来源最新上架版本锁定的默认分支名；非 Git 来源为 {@code null}
 * @param labels 已挂载标签；查询服务返回空列表，由控制器经 {@link #withLabels} 填入
 * @param manualInstallCommand 当前受限版本的手工安装命令
 * @param canManageLifecycle 调用方能否管理该插件的生命周期（改可见性、撤版本等）
 * @param status 插件状态（{@code ACTIVE} / {@code ARCHIVED}）
 * @param hidden 是否被平台隐藏
 * @param publishedVersion 最新已上架版本快照；未上架为 {@code null}
 * @param hasPendingWork 是否有待处理的版本工作（审核中 / 发布中 / 待上架）
 * @param resolutionMode 本次响应的解析口径：{@code PUBLISHED}（已上架）或 {@code OWNER_PREVIEW}（作者看自己的未上架插件）
 * @param ownerPreviewVersion 未上架的最新版本；{@code PUBLISHED} 口径下恒为 {@code null}
 */
public record PluginDetailResponse(Long id,
                                   String namespace,
                                   String slug,
                                   String packageName,
                                   String displayName,
                                   String summary,
                                   String iconUrl,
                                   String ownerId,
                                   String ownerDisplayName,
                                   @io.swagger.v3.oas.annotations.media.Schema(nullable = true, format = "uri",
                                           description = "Absolute public plugin page URL, or null when no trusted public website is configured")
                                   String webUrl,
                                   String visibility,
                                   boolean namespaceIsPublic,
                                   String statusKey,
                                   String noticeKey,
                                   long promptCopyCount,
                                   String latestVersion,
                                   String installPrompt,
                                   String npmRegistry,
                                   String gitUrl,
                                   String gitCommit,
                                   String gitBranch,
                                   List<LabelDto> labels,
                                   String manualInstallCommand,
                                   boolean canManageLifecycle,
                                   com.scb.dshhub.domain.plugin.PluginStatus status,
                                   boolean hidden,
                                   PluginSummaryResponse.PublishedVersion publishedVersion,
                                   boolean hasPendingWork,
                                   ResolutionMode resolutionMode,
                                   OwnerPreviewVersion ownerPreviewVersion) {

    /**
     * 以本响应为底替换标签列表，供控制器装配响应时使用。
     *
     * <p>查询服务只产出"与标签无关"的详情投影，{@code labels} 在那里是空列表；标签由控制器
     * 调标签应用服务取回后经此方法填入。这样详情与 {@code GET /labels} 能共用同一个应用服务，
     * 排序与展示名口径不会两处维护。
     *
     * @param labels 已挂载的标签；{@code null} 按空列表处理
     * @return 替换标签后的新响应
     */
    public PluginDetailResponse withLabels(List<LabelDto> labels) {
        return new PluginDetailResponse(id, namespace, slug, packageName, displayName, summary, iconUrl,
                ownerId, ownerDisplayName, webUrl, visibility, namespaceIsPublic, statusKey, noticeKey,
                promptCopyCount, latestVersion, installPrompt, npmRegistry, gitUrl, gitCommit, gitBranch,
                labels != null ? labels : List.of(),
                manualInstallCommand, canManageLifecycle, status, hidden, publishedVersion, hasPendingWork,
                resolutionMode, ownerPreviewVersion);
    }

    /** 详情的两种解析口径；与技能侧 {@code ResolutionMode} 同名同义。 */
    public enum ResolutionMode {
        /** 有已上架版本，走公开口径。 */
        PUBLISHED,
        /** 尚未上架，只有作者本人能看到这份预览。 */
        OWNER_PREVIEW
    }

    /**
     * 作者预览的版本快照。
     *
     * <p>只在 {@link ResolutionMode#OWNER_PREVIEW} 下非空。{@code publishError} 是脱敏后的稳定错误码
     * （与「我的插件」同一组字段、同一口径），前端按码取文案，<b>不</b>解析文本。
     *
     * @param version 版本号
     * @param status 版本状态（{@code UPLOADED} / {@code PENDING_REVIEW} / {@code PUBLISHING} /
     *               {@code PUBLISHING} / {@code REJECTED}）
     * @param sourceType 来源（{@code npm} / {@code git} / {@code zip} / {@code folder}）
     * @param publishAttempt 已失败的发布次数
     * @param publishError 最近一次发布的脱敏失败原因；没有失败时为 {@code null}
     */
    public record OwnerPreviewVersion(String version,
                                      String status,
                                      String sourceType,
                                      int publishAttempt,
                                      String publishError) {
    }
}
