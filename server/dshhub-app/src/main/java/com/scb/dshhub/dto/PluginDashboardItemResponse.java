package com.scb.dshhub.dto;

/**
 * 「我的插件」列表的一行（{@code design §7.3} {@code GET /api/v1/me/plugins} 的 {@code items[]}）。
 *
 * <p>与市场卡片的差别只在"谁在看"：作者视角要能看见<b>未上架</b>的插件（{@code PENDING} /
 * {@code HIDDEN} / {@code BLOCKED}），所以这里的 {@code status} 是插件生命周期状态，
 * 而不是可见性四档文案。
 *
 * <p>三条刻意不给的东西（{@code §16} S26 ④、{@code PRD §10}）：
 * <ul>
 *   <li>不给 {@code viewCount}：浏览数不进任何界面；</li>
 *   <li>不给任何 verdict / 扫描字段：裁决只在提交者视图与审核页出现，且那份数据来自
 *       {@code /scan-reports/{id}}，不混进列表投影；</li>
 *   <li>不给 {@code promptCopyCount} 之外的热度字段（安装量 / 下载量）：同一份数字三处同源，
 *       多一个口径就会出现"卡片 128、详情 131"这种解释不清的差异。</li>
 * </ul>
 *
 * @param namespace 空间 slug
 * @param slug 插件 slug
 * @param packageName npm 包名
 * @param status 插件生命周期状态（{@code PENDING}/{@code PUBLISHED}/{@code HIDDEN}/{@code ARCHIVED}
 *     四档派生展示态，**不是** {@code PluginStatus} 的取值；{@code PluginStatus} 只有 ACTIVE/ARCHIVED）
 * @param visibility 可见范围
 * @param namespaceIsPublic 所属空间是否公开（与 {@code visibility} 成对使用，判定表见 {@code PRD §8.4}）
 * @param statusKey 状态文案 i18n key（可见性策略单点决定）
 * @param noticeKey 稳定说明句 i18n key；完全公开时为 {@code null}
 * @param latestVersion 当前最新已上架版本；无 {@code PUBLISHED} 版本时为 {@code null}
 * @param promptCopyCount 复制提示词次数（与详情页、市场卡片同源同字段）
 * @param awaitingPublishVersion 停在"待上架"（APPROVED，或免审退回的 SCAN_PASSED）的最新上传型来源版本号；
 *     无此类版本时为 {@code null}。作者凭它看到「已通过审核，等待发布」（design §4.6 附表）
 * @param publishError 该待上架版本的脱敏失败原因（稳定错误码，前端按码取文案）；
 *     {@code null} 表示尚未失败（排队中）或没有待上架版本
 */
public record PluginDashboardItemResponse(String namespace,
                                          String slug,
                                          String packageName,
                                          String status,
                                          String visibility,
                                          boolean namespaceIsPublic,
                                          String statusKey,
                                          String noticeKey,
                                          String latestVersion,
                                          long promptCopyCount,
                                          String awaitingPublishVersion,
                                          String publishError) {
}
