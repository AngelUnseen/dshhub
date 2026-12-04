package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import java.util.List;
import java.util.Objects;

/**
 * 索引 {@code plugins[]} 的一项（design §8.1 字段映射表）。
 *
 * <p>白名单字段集：{@code name} / {@code title} / {@code description} / {@code icon} / {@code author} /
 * {@code homepage} / {@code repository} / {@code metadata.category} / {@code versions}。任何扫描字段、
 * 凭据与站内统计都不会出现在这里。
 *
 * <p>{@code pluginKey} 是**内部字段**：只用于 §8.4 第 14 条的唯一性断言与图标键核对，
 * {@link IndexDocumentWriter} 不写它；{@code icon} 才是对外发布的相对路径。
 *
 * @param pluginKey 内部标识（16 位小写十六进制），不序列化
 * @param name npm 包名（{@code plugin.package_name}，不是 {@code namespace/slug}）
 * @param title 标题；{@code en} 必需
 * @param description 一句话简介；可为 {@code null}（整键省略）
 * @param icon 相对路径 {@code icons/{pluginKey}.{ext}}；无图标为 {@code null}
 * @param author 作者展示名；可为 {@code null}
 * @param homepage 详情页绝对 URL
 * @param repositoryUrl 仓库地址；可为 {@code null}
 * @param category 主标签 slug；无标签为 {@code null}（整键省略）
 * @param versions 全部 {@code PUBLISHED} 版本，按上架时间倒序，至少一项
 */
public record DshIndexPlugin(String pluginKey,
                            String name,
                            LocalizedText title,
                            LocalizedText description,
                            String icon,
                            String author,
                            String homepage,
                            String repositoryUrl,
                            String category,
                            List<DshIndexVersion> versions) {

    public DshIndexPlugin {
        Objects.requireNonNull(pluginKey, "pluginKey must not be null");
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(title, "title must not be null");
        Objects.requireNonNull(homepage, "homepage must not be null");
        versions = versions == null ? List.of() : List.copyOf(versions);
    }
}
