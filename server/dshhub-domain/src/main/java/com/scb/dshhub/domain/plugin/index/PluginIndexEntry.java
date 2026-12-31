package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.plugin.Plugin;
import java.util.List;
import java.util.Objects;

/**
 * 一个插件的索引投影：聚合 + 空间投影 + 作者展示名 + 主标签 + 图标 + 已上架版本。
 *
 * <p>主标签来自 {@code plugin_label} ⋈ {@code label_definition}（裁决 D7），由查询侧算好后传进来；
 * 这里不读 {@link Plugin#getLabelIds()}。
 *
 * <p>作者展示名同样由查询侧解析：插件行只存 {@code owner_id}，展示名来自
 * {@code user_account.display_name}，领域层不直接依赖用户仓储。
 *
 * @param plugin 插件聚合（只需要 {@code PUBLISHED} 的那批）
 * @param namespaceSlug 空间 slug（拼 homepage / 安装文档路径）
 * @param namespaceDisplayName 空间展示名（作者缺失时的回落值）
 * @param ownerDisplayName 归属人展示名（{@code user_account.display_name}）；账号缺失为 {@code null}
 * @param primaryCategorySlug 主标签 slug；无标签为 {@code null}
 * @param iconObjectKey 头像对象键 {@code plugin-avatars/{pluginId}/{uuid}.{ext}}（或存量 {@code dsh/icons/...}）；无图标为 {@code null}
 * @param versions 已上架版本，按上架时间倒序
 */
public record PluginIndexEntry(Plugin plugin,
                               String namespaceSlug,
                               String namespaceDisplayName,
                               String ownerDisplayName,
                               String primaryCategorySlug,
                               String iconObjectKey,
                               List<PluginIndexVersionRow> versions) {

    public PluginIndexEntry {
        Objects.requireNonNull(plugin, "plugin must not be null");
        Objects.requireNonNull(namespaceSlug, "namespaceSlug must not be null");
        versions = versions == null ? List.of() : List.copyOf(versions);
    }

    public String packageName() {
        return plugin.getPackageName();
    }
}
