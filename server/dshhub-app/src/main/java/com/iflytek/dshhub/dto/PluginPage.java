package com.iflytek.dshhub.dto;

import java.util.List;

/**
 * 市场页插件列表的一页（{@code design §7.1} {@code GET /api/v1/plugins}）。
 *
 * <p>为什么只给 {@code items} + {@code total}：前端"加载更多"按页追加，
 * 需要的是"还有没有下一页"与"结果数"，而不是后端算好的页码序列——
 * 页码序列会让"翻到第 5 页时有人新上架"变成同一页内容重复出现。
 *
 * @param items 本页卡片
 * @param total 过滤后的总数（不含可见性过滤之外的客户端筛选）
 */
public record PluginPage(List<PluginCardResponse> items, long total) {

    /** 空页：调用方不必自己判空构造。 */
    public static PluginPage empty() {
        return new PluginPage(List.of(), 0L);
    }
}
