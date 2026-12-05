package com.scb.dshhub.dto;

import java.util.List;

/**
 * {@code GET /api/v1/plugins/{namespace}/{slug}} 的响应体（design §7.2.1、§7.3）。
 *
 * <p>三条不能违反的口径：
 * <ol>
 *   <li>{@code installPrompt} <b>只有一个</b>：句中两处版本由服务端同一个变量拼两次，
 *       逐字符相等且等于构造响应那一刻的最新 {@code PUBLISHED} 版本；前端不得拼、不得替换；</li>
 *   <li>{@code versions[]} 是只读历史，键集合见 {@link PluginVersionSummaryResponse}，
 *       不含逐版本提示词与安装路径；</li>
 *   <li>{@code visibility} 与 {@code namespaceIsPublic} <b>成对下发</b>：只给一个必然渲染错
 *       （{@code PUBLIC} 落私有空间仍是"上架但不进索引"）。</li>
 * </ol>
 *
 * <p>不下发任何披露字段（裁决 / 能力 / 红线 / 证据 / 摘要 / 免责）：用户侧本期不展示披露。
 *
 * @param namespace 空间 slug
 * @param slug 插件 slug
 * @param packageName npm 包名
 * @param displayName 展示名（单语）；为空时前端回落 {@code packageName}
 * @param summary 一句话简介（单语）；可为 {@code null}
 * @param iconUrl 图标绝对 URL；无图标为 {@code null}（前端用首字母占位）
 * @param author 作者展示名（由 {@code owner_id} 回查用户账号）；可为 {@code null}
 * @param homepage 详情页绝对 URL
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
 * @param versions 只读版本历史
 * @param manualInstallCommand 当前受限版本的手工安装命令
 * @param resolutionMode 本次响应的解析口径：{@code PUBLISHED}（已上架）或 {@code OWNER_PREVIEW}（作者看自己的未上架插件）
 * @param ownerPreviewVersion 未上架的最新版本；{@code PUBLISHED} 口径下恒为 {@code null}
 */
public record PluginDetailResponse(String namespace,
                                   String slug,
                                   String packageName,
                                   String displayName,
                                   String summary,
                                   String iconUrl,
                                   String author,
                                   String homepage,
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
                                   List<PluginVersionSummaryResponse> versions,
                                   List<LabelDto> labels,
                                   boolean canManageLabels,
                                   String manualInstallCommand,
                                   boolean canManageLifecycle,
                                   com.scb.dshhub.domain.plugin.PluginStatus status,
                                   boolean hidden,
                                   PluginSummaryResponse.PublishedVersion publishedVersion,
                                   boolean hasPendingWork,
                                   ResolutionMode resolutionMode,
                                   OwnerPreviewVersion ownerPreviewVersion) {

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
     * @param status 版本状态（{@code SCAN_PASSED} / {@code PENDING_REVIEW} / {@code APPROVED} /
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
