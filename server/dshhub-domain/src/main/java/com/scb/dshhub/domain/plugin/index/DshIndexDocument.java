package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import java.util.List;
import java.util.Objects;

/**
 * {@code /dsh/index.json} 的 format 1 文档（design §8.1、§7.3）。
 *
 * <p>必需键：{@code format} / {@code title} / {@code plugins}；{@code description} 缺失时整键省略。
 * 该记录是"白名单字段集"的唯一表达：序列化走 {@link IndexDocumentWriter} 逐键写，
 * 不存在"从 Map 拼文档"的路径（§8.4 第 11 条、第 17 条）。
 *
 * @param format 固定 {@code 1}
 * @param title 站点标题
 * @param description 站点一句话介绍；可为 {@code null}
 * @param categories 可见标签词表；序列化为 {@code metadata.categories} 对象映射，
 *                   可为空映射（不省略该键，输出 {@code {}}）
 * @param plugins 收录的插件
 */
public record DshIndexDocument(int format,
                               LocalizedText title,
                               LocalizedText description,
                               List<DshIndexCategory> categories,
                               List<DshIndexPlugin> plugins) {

    public DshIndexDocument {
        Objects.requireNonNull(title, "title must not be null");
        categories = categories == null ? List.of() : List.copyOf(categories);
        plugins = plugins == null ? List.of() : List.copyOf(plugins);
    }
}
