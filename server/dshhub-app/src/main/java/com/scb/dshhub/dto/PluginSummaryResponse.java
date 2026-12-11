package com.scb.dshhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import com.scb.dshhub.domain.plugin.PluginStatus;
import java.time.Instant;
import java.util.List;

/**
 * 插件摘要响应对象
 *
 * @param id 插件 ID；平台治理端点（{@code /api/v1/admin/plugins/{pluginId}/hide|unhide}）
 *        按 ID 寻址，与技能侧 {@code SkillSummaryResponse#id} 同口径下发
 * @param namespace 空间 slug
 * @param slug 插件 slug
 * @param packageName npm 包名（卡片标题缺省展示它）
 * @param displayName 展示名（单语）；为空时前端回落 {@code packageName}
 * @param summary 一句话简介（单语）；为 {@code null} 时卡片不占位
 * @param avatarUrl 图标绝对 URL；无图标为 {@code null}（前端用首字母占位）
 * @param author 作者展示名（由 {@code owner_id} 回查用户账号）；可为 {@code null}
 * @param status 插件生命周期状态
 * @param publishedVersion 当前最新已上架版本的生命周期摘要；与技能侧同用
 *        {@link PluginLifecycleVersionResponse}，无 {@code PUBLISHED} 版本时为 {@code null}。
 *        版本号只从这里读，不再另发扁平的 {@code latestVersion}
 * @param promptCopyCount 复制提示词次数（与详情页、「我的插件」同源同字段）
 * @param visibility 可见范围（市场页只列 {@code PUBLIC}）
 * @param namespaceIsPublic 所属空间是否公开（市场页只列公开空间）
 * @param statusKey 状态文案 i18n key（由可见性策略单点决定）
 * @param noticeKey 稳定说明句 i18n key；完全公开时为 {@code null}
 * @param labels 显式请求 {@code include=labels} 时返回的标签
 * @param awaitingPublishVersion 个人列表中的待发布版本；无此类版本时省略
 * @param publishError 待发布版本的脱敏错误码；无错误时省略
 * @param hidden 与 status 正交的隐藏标志；true 时前端「已隐藏」优先于状态文案
 * @param managementState 作者工作区投影；只在「我的插件」下发，市场与空间列表恒为 {@code null}。
 *        与技能侧 {@code SkillSummaryResponse#managementState} 同位置同用途——公开发现链路不带管理字段
 * @param headlineVersion 头条版本：有已上架版本时等于 {@code publishedVersion}，否则取 owner 在途版本；
 *        与技能侧 {@code SkillSummaryResponse#headlineVersion} 同形同义，列表徽标以它为准
 * @param ownerPreviewVersion 比已上架版本更新的在途工作版本；**只对作者本人与空间管理者下发**，
 *        市场与空间列表恒为 {@code null}（判定见 {@code PluginLifecycleProjectionService#projectForViewer}）。
 *        与技能侧同名字段同义：待审 / 发布中 / 发布失败 / 已拒绝都从这里读，不再另发扁平字段
 * @param resolutionMode 版本解析口径 {@code PUBLISHED} / {@code OWNER_PREVIEW} / {@code NONE}；
 *        与技能侧同名同义，前端据此判断"当前看到的是公开版本还是作者预览"
 * @param updatedAt 插件最后更新时间（{@code @PreUpdate} 统一维护）；与技能侧
 *        {@code SkillSummaryResponse#updatedAt} 同位置同用途——市场卡片底部用它渲染时间行
 */
public record PluginSummaryResponse(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long id,
                                    String namespace,
                                    String slug,
                                    String packageName,
                                    String displayName,
                                    String summary,
                                    String avatarUrl,
                                    String author,
                                    PluginStatus status,
                                    PluginLifecycleVersionResponse publishedVersion,
                                    Long promptCopyCount,
                                    String visibility,
                                    boolean namespaceIsPublic,
                                    String statusKey,
                                    String noticeKey,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) List<LabelDto> labels,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) String awaitingPublishVersion,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) String publishError,
                                    boolean hidden,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) ManagementState managementState,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) PluginLifecycleVersionResponse headlineVersion,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) PluginLifecycleVersionResponse ownerPreviewVersion,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) String resolutionMode,
                                    Instant updatedAt) {

    public PluginSummaryResponse(Long id, String namespace, String slug, String packageName, String displayName,
            String summary, String avatarUrl, String author, PluginStatus status,
            PluginLifecycleVersionResponse publishedVersion, Long promptCopyCount, String visibility,
            boolean namespaceIsPublic, String statusKey, String noticeKey, List<LabelDto> labels) {
        this(id, namespace, slug, packageName, displayName, summary, avatarUrl, author, status,
                publishedVersion, promptCopyCount, visibility, namespaceIsPublic, statusKey, noticeKey, labels,
                null, null, false, null, null, null, null, null);
    }

    public PluginSummaryResponse(Long id, String namespace, String slug, String packageName, String displayName,
            String summary, String avatarUrl, String author, PluginStatus status,
            PluginLifecycleVersionResponse publishedVersion, Long promptCopyCount, String visibility,
            boolean namespaceIsPublic, String statusKey, String noticeKey, List<LabelDto> labels,
            String awaitingPublishVersion, String publishError) {
        this(id, namespace, slug, packageName, displayName, summary, avatarUrl, author, status,
                publishedVersion, promptCopyCount, visibility, namespaceIsPublic, statusKey, noticeKey, labels,
                awaitingPublishVersion, publishError, false, null, null, null, null, null);
    }

    public PluginSummaryResponse withLabels(List<LabelDto> labels) {
        return new PluginSummaryResponse(id, namespace, slug, packageName, displayName, summary, avatarUrl, author,
                status, publishedVersion, promptCopyCount, visibility, namespaceIsPublic,
                statusKey, noticeKey, labels, awaitingPublishVersion, publishError, hidden, managementState,
                headlineVersion, ownerPreviewVersion, resolutionMode, updatedAt);
    }

    public PluginSummaryResponse withManagementState(ManagementState state) {
        return new PluginSummaryResponse(id, namespace, slug, packageName, displayName, summary, avatarUrl, author,
                status, publishedVersion, promptCopyCount, visibility, namespaceIsPublic,
                statusKey, noticeKey, labels, awaitingPublishVersion, publishError, hidden, state,
                headlineVersion, ownerPreviewVersion, resolutionMode, updatedAt);
    }

    /**
     * 作者工作区投影，与技能侧 {@code SkillSummaryResponse.ManagementState} 同形同义。
     *
     * <p>字段逐项对齐技能侧：
     * <ul>
     *   <li>{@code requestedVisibility}：待审版本申请的目标可见范围（取 {@code review_task}
     *       上 {@code plugin_requested_visibility} 非空且 {@code PENDING} 的那条），列表据此显示
     *       「待审可见范围：…」；</li>
     *   <li>{@code reviewTaskId}：同一条审核任务的主键，与技能侧同名同义，供后续深链定位；</li>
     *   <li>{@code ownerReadOnly}：「作者已不在该 TEAM 空间，写权被回收」
     *       （判定见 {@code PluginOwnerAccessPolicy#isReadOnly}）。</li>
     * </ul>
     *
     * <p>技能侧还带 {@code promotionRole} 与关联坐标（{@code relatedNamespace} / {@code relatedSlug}）。
     * 插件**没有推广模型**：{@code plugin} 实体没有 {@code source_plugin_id} 之类的副本关系，
     * 也没有 promotion 记录，因此这三个字段在插件侧不存在，不是遗漏。
     */
    @Schema(name = "PluginManagementState")
    public record ManagementState(String requestedVisibility, Long reviewTaskId, boolean ownerReadOnly) {
        /** 只读降级：其余管理字段为空。 */
        public ManagementState(boolean ownerReadOnly) {
            this(null, null, ownerReadOnly);
        }
    }
}
