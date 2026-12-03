package com.scb.dshhub.domain.plugin.metadata;

/**
 * 索引协议里的四语言文案（design §8.4 第 9 条）。
 *
 * <p>三条硬约束：
 * <ol>
 *   <li>{@code en} 必须存在且非空白——索引协议把 {@code title.en} 列为必需（§8.4 第 3 条）；</li>
 *   <li>缺语言的键<b>整体省略</b>，绝不写 {@code null}（§8.4 第 11 条）；</li>
 *   <li>本记录只承载数据，不做 locale 解析——回落规则由装配方决定，避免第二处判定。</li>
 * </ol>
 *
 * @param zh 中文文案；缺失为 {@code null}
 * @param en 英文文案；有文案时必填（{@link #hasEnglish()}）
 * @param ko 韩语文案；缺失为 {@code null}
 * @param ru 俄语文案；缺失为 {@code null}
 */
public record LocalizedText(String zh, String en, String ko, String ru) {

    /** 归一化空白：{@code null} 与全空白都折算成 {@code null}，供 writer 做"键级省略"。 */
    public LocalizedText {
        zh = normalize(zh);
        en = normalize(en);
        ko = normalize(ko);
        ru = normalize(ru);
    }

    /** 只有英文的文案（标签名等缺翻译场景的唯一合法形态）。 */
    public static LocalizedText enOnly(String en) {
        return new LocalizedText(null, en, null, null);
    }

    /**
     * 四语言构造；{@code ko} / {@code ru} 缺翻译时回落 {@code en}（标签是运营数据，
     * 缺翻译不该让索引构建失败，见 design §8.6）。
     */
    public static LocalizedText of(String zh, String en, String ko, String ru) {
        String english = normalize(en);
        if (english == null) {
            return new LocalizedText(zh, null, normalize(ko), normalize(ru));
        }
        return new LocalizedText(zh, english,
                normalize(ko) == null ? english : ko,
                normalize(ru) == null ? english : ru);
    }

    /** 是否有可用的英文文案；索引校验第 3 条据此判定。 */
    public boolean hasEnglish() {
        return en != null;
    }

    /** 除英文外是否还有其他语言；用于判断"整个键是否可省略"。 */
    public boolean isBlank() {
        return zh == null && en == null && ko == null && ru == null;
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
