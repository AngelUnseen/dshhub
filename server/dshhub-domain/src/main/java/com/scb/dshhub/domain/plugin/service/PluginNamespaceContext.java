package com.scb.dshhub.domain.plugin.service;

import java.util.Objects;

/**
 * 可见性判定使用的只读空间投影。
 *
 * <p>现有 {@code namespace} 表没有 {@code is_public} 列，T02 冻结的单文件迁移也不加列
 * （design §6.2），因此由调用方从自己的空间公开性来源提供该快照。策略本身保持纯函数，
 * 绝不按空间名、slug 或路由猜测公开性。
 *
 * @param id 命名空间 id
 * @param slug 命名空间 slug，仅用于诊断
 * @param isPublic 是否为公开空间
 */
public record PluginNamespaceContext(Long id, String slug, boolean isPublic) {

    public PluginNamespaceContext {
        Objects.requireNonNull(id, "namespace id must not be null");
        Objects.requireNonNull(slug, "namespace slug must not be null");
    }

    public static PluginNamespaceContext publicNamespace(Long id, String slug) {
        return new PluginNamespaceContext(id, slug, true);
    }

    public static PluginNamespaceContext privateNamespace(Long id, String slug) {
        return new PluginNamespaceContext(id, slug, false);
    }
}
