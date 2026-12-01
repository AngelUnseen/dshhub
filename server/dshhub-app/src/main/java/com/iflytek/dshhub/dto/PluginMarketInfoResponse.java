package com.iflytek.dshhub.dto;

import java.time.Instant;

/**
 * {@code GET /api/v1/plugins/market} 的响应体（design §7.1）。
 *
 * <p>索引源地址由后端生成，前端不拼接：前端拼 URL 会在子路径部署（{@code DSHHUB_WEB_BASE_PATH}）
 * 下直接错位，而错位的表现是"索引源拉不到"这种最难定位的故障。
 *
 * @param indexUrl 索引源地址（绝对 URL，含 base path）
 * @param installIndexDocUrl 安装索引文档地址（绝对 URL，含 base path）
 * @param enabled 市场开关是否打开；关闭时 {@code /dsh/index.json} 返回 503
 * @param uploadSourcesEnabled 私服匿名只读自检是否通过；{@code false} 时前端禁用 zip / 文件夹来源
 * @param indexState 索引运行时状态
 */
public record PluginMarketInfoResponse(String indexUrl,
                                       String installIndexDocUrl,
                                       boolean enabled,
                                       boolean uploadSourcesEnabled,
                                       IndexState indexState) {

    /**
     * 索引运行时状态。
     *
     * @param dirty 是否仍有未生效的标脏
     * @param gen 当前认领到的世代号
     * @param lastBuiltAt 最近一次构建成功时间；从未成功为 {@code null}
     * @param pluginCount 最近一次成功构建收录的插件数
     */
    public record IndexState(boolean dirty, long gen, Instant lastBuiltAt, int pluginCount) {
    }
}
