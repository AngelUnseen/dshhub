package com.iflytek.dshhub.dto;

/**
 * {@code GET /api/v1/plugins/{namespace}/{slug}/versions/{version}/security-scan} 的响应体
 * （design §7.1，v2.20 ② 全撤）。
 *
 * <p><b>为什么这里只有一个字段</b>：用户侧本期不展示任何扫描披露——详情页、市场卡片、
 * 安装文档都不渲染裁决徽标、能力清单、红线列表、{@code 文件:行号} 证据、扫描器版本/时间
 * 与任何摘要文案（{@code PRD §1.2}、{@code §5.1}、{@code §7.3}、{@code §11} 验收 23–24）。
 * 既然界面什么都不画，接口就什么都不能给：
 * <ul>
 *   <li>给一个 {@code verdict} 字段，就会有人在前端顺手渲染成徽标——这正是 v2.20 ② 推翻的做法；</li>
 *   <li>给 {@code toolVersion} / {@code scannedAt}，就把"什么时候用什么工具扫的"变成可缓存、
 *       可截图、可被当成"通过安全检测"来引用的外部事实；</li>
 *   <li>给 {@code summary} / {@code capabilities}，等于把治理侧资产搬到匿名接口上。</li>
 * </ul>
 *
 * <p>因此本 DTO 只回答一个界面确实用得上、且不含任何结论的问题：
 * <b>"这个版本有没有一次成功的扫描"</b>（{@link #SUCCEEDED}）；没有成功报告时端点直接 404，
 * 而不是返回一个"未知/失败"的枚举——把失败原因也咽下去，避免"扫描未完成"被误读成结论。
 *
 * <p>字段集由 {@code PluginScanSummaryServiceTest} 逐键锁死：新增任何字段都会让它变红。
 *
 * @param scanStatus 只有 {@link #SUCCEEDED} 一个取值
 */
public record PluginScanSummaryResponse(String scanStatus) {

    /** 唯一取值：能返回 200 就说明该版本存在一次 {@code status=SUCCESS} 的扫描报告。 */
    public static final String SUCCEEDED = "SUCCEEDED";

    /** 构造唯一合法取值，避免调用方拼出第二个字符串。 */
    public static PluginScanSummaryResponse succeeded() {
        return new PluginScanSummaryResponse(SUCCEEDED);
    }
}
