package com.scb.dshhub.domain.plugin.service;

/**
 * 可见性唯一判定入口的返回值（design §3.1 类图）。
 *
 * <p>唯一完全公开的场景下 {@code noticeKey} 为 {@code null}；调用方不得自行编造字面量替换。
 * 四个字段都由详情页、安装文档、图标、包内文件、站内列表与索引生成原样消费。
 *
 * @param inIndex 是否允许进入公共索引
 * @param canView 该调用方是否能看见插件
 * @param statusKey 四档状态文案的 i18n key
 * @param noticeKey 稳定说明句的 i18n key；完全公开时为 {@code null}
 */
public record VisibilityDecision(boolean inIndex, boolean canView, String statusKey, String noticeKey) {
}
