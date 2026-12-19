package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import java.util.Objects;

/**
 * 索引 {@code metadata.categories} 的一项：可见标签（design §8.1、§8.6）。
 *
 * <p>序列化形态是<b>对象映射</b> {@code { "<slug>": { "title": {...} } }}：{@link #id()} 作为键，
 * 不单独写 {@code id} 字段。官方 parser 要求该键为对象，写成数组会整份拒绝。
 *
 * <p>{@code id} 是标签 slug（不是数字主键），{@code title} 取 {@code label_translation}；
 * 与技能市场同一张词表，插件侧不维护第二份。
 *
 * @param id 标签 slug（{@code ^[a-z0-9][a-z0-9-]{0,63}$}）
 * @param title 标签标题
 */
public record DshIndexCategory(String id, LocalizedText title) {

    public DshIndexCategory {
        Objects.requireNonNull(id, "category id must not be null");
        Objects.requireNonNull(title, "category title must not be null");
    }
}
