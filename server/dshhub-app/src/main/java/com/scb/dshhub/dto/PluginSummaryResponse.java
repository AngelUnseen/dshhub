package com.scb.dshhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import java.util.List;

/**
 * 插件摘要响应对象
 *
 * @param namespace 空间 slug
 * @param slug 插件 slug
 * @param packageName npm 包名（卡片标题缺省展示它）
 * @param title 标题（zh/en）；两者皆空时为 {@code null}
 * @param description 一句话简介；为 {@code null} 时卡片不占位
 * @param iconUrl 图标绝对 URL；无图标为 {@code null}（前端用首字母占位）
 * @param author 作者展示名；可为 {@code null}
 * @param latestVersion 当前最新已上架版本；无 {@code PUBLISHED} 版本时为 {@code null}
 * @param status 插件生命周期状态
 * @param publishedVersion 当前最新已上架版本的生命周期摘要
 * @param promptCopyCount 复制提示词次数（与详情页、「我的插件」同源同字段）
 * @param visibility 可见范围（市场页只列 {@code PUBLIC}）
 * @param namespaceIsPublic 所属空间是否公开（市场页只列公开空间）
 * @param statusKey 状态文案 i18n key（由可见性策略单点决定）
 * @param noticeKey 稳定说明句 i18n key；完全公开时为 {@code null}
 * @param labels 显式请求 {@code include=labels} 时返回的标签
 * @param awaitingPublishVersion 个人列表中的待发布版本；无此类版本时省略
 * @param publishError 待发布版本的脱敏错误码；无错误时省略
 * @param hidden 与 status 正交的隐藏标志；true 时前端「已隐藏」优先于状态文案
 */
public record PluginSummaryResponse(@JsonIgnore @Schema(hidden = true) Long id,
                                    String namespace,
                                    String slug,
                                    String packageName,
                                    LocalizedText title,
                                    LocalizedText description,
                                    String iconUrl,
                                    String author,
                                    String latestVersion,
                                    PluginStatus status,
                                    PublishedVersion publishedVersion,
                                    long promptCopyCount,
                                    String visibility,
                                    boolean namespaceIsPublic,
                                    String statusKey,
                                    String noticeKey,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) List<SkillLabelDto> labels,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) Management management,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) String awaitingPublishVersion,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) String publishError,
                                    boolean hidden) {
    public PluginSummaryResponse(Long id, String namespace, String slug, String packageName, LocalizedText title,
            LocalizedText description, String iconUrl, String author, String latestVersion, PluginStatus status,
            PublishedVersion publishedVersion, long promptCopyCount, String visibility, boolean namespaceIsPublic,
            String statusKey, String noticeKey, List<SkillLabelDto> labels, Management management) {
        this(id, namespace, slug, packageName, title, description, iconUrl, author, latestVersion, status,
                publishedVersion, promptCopyCount, visibility, namespaceIsPublic, statusKey, noticeKey, labels,
                management, null, null, false);
    }

    public PluginSummaryResponse(Long id, String namespace, String slug, String packageName, LocalizedText title,
            LocalizedText description, String iconUrl, String author, String latestVersion, PluginStatus status,
            PublishedVersion publishedVersion, long promptCopyCount, String visibility, boolean namespaceIsPublic,
            String statusKey, String noticeKey, List<SkillLabelDto> labels, Management management,
            String awaitingPublishVersion, String publishError) {
        this(id, namespace, slug, packageName, title, description, iconUrl, author, latestVersion, status,
                publishedVersion, promptCopyCount, visibility, namespaceIsPublic, statusKey, noticeKey, labels,
                management, awaitingPublishVersion, publishError, false);
    }

    public PluginSummaryResponse withPublication(String awaitingPublishVersion, String publishError) {
        return new PluginSummaryResponse(id, namespace, slug, packageName, title, description, iconUrl, author,
                latestVersion, status, publishedVersion, promptCopyCount, visibility, namespaceIsPublic,
                statusKey, noticeKey, labels, management, awaitingPublishVersion, publishError, hidden);
    }

    public PluginSummaryResponse withLabels(List<SkillLabelDto> labels) {
        return new PluginSummaryResponse(id, namespace, slug, packageName, title, description, iconUrl, author,
                latestVersion, status, publishedVersion, promptCopyCount, visibility, namespaceIsPublic,
                statusKey, noticeKey, labels, management, awaitingPublishVersion, publishError, hidden);
    }

    public record PublishedVersion(Long id, String version, PluginVersionStatus status, Long publishTimestamp) {}

    public record Management(PluginStatus status, IndexStatus indexStatus, boolean canManageVisibility,
                             boolean driftHit) {}

    public enum IndexStatus {
        listed, pending, privateNamespace, notPublic, redLine, noListedVersion
    }
}
