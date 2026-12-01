package com.iflytek.dshhub.dto;

import java.util.List;

/**
 * 「我的插件」列表的一页（{@code design §7.3}）。
 *
 * <p>形状与 {@link PluginPage} 一致（{@code items} + {@code total}），
 * 但元素是 {@link PluginDashboardItemResponse}：作者视角要带生命周期状态，
 * 而市场卡片不能带（用户侧不该看到"待审"这种流程位置）。
 *
 * @param items 本页条目
 * @param total 该用户的插件总数（过滤后）
 */
public record PluginDashboardPage(List<PluginDashboardItemResponse> items, long total) {

    /** 空页。 */
    public static PluginDashboardPage empty() {
        return new PluginDashboardPage(List.of(), 0L);
    }
}
