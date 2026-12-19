package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import java.util.List;
import java.util.Objects;

/**
 * 一次索引构建的输入：站点级文案 + 标签词表 + 已通过收录前置条件的插件。
 *
 * <p>收录前置条件（design §8.1）在<b>查询侧</b>已经判定完毕：本输入里的每个
 * {@link PluginIndexEntry} 都已经满足 {@code Plugin#isPublished()}（容器 ACTIVE、未隐藏、有已发布版本），
 * 且 {@code PluginVisibilityPolicy.evaluate(...).inIndex == true}。装配方不再重判可见性
 * ——否则就是第二处判定入口（§8.4 的 18 条校验里刻意<b>不含</b>可见范围）。
 *
 * @param title 站点标题
 * @param description 站点一句话介绍；可为 {@code null}
 * @param categories 可见标签词表（序列化为对象映射；可为空，但键不省略）
 * @param plugins 收录的插件
 */
public record PluginIndexInput(LocalizedText title,
                               LocalizedText description,
                               List<DshIndexCategory> categories,
                               List<PluginIndexEntry> plugins) {

    public PluginIndexInput {
        Objects.requireNonNull(title, "index title must not be null");
        categories = categories == null ? List.of() : List.copyOf(categories);
        plugins = plugins == null ? List.of() : List.copyOf(plugins);
    }
}
